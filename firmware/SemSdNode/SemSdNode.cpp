#include <Arduino.h>
#include <BLE2902.h>
#include <BLEDevice.h>
#include <DHT.h>
#include <SD.h>
#include <SPI.h>
#include <atomic>
#include <cJSON.h>
#include <mbedtls/base64.h>

// Set these from the verified wiring, never from the generic board defaults.
#if !defined(SEM_SD_SCK) || !defined(SEM_SD_MISO) || !defined(SEM_SD_MOSI) || !defined(SEM_SD_CS)
#error "Provide SEM_SD_SCK, SEM_SD_MISO, SEM_SD_MOSI and SEM_SD_CS as build flags."
#endif

namespace {
constexpr char serviceId[] = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
constexpr char rxId[] = "6e400002-b5a3-f393-e0a9-e50e24dcca9e";
constexpr char txId[] = "6e400003-b5a3-f393-e0a9-e50e24dcca9e";
constexpr char logPath[] = "/sem-v1.bin";
constexpr uint32_t logMagic = 0x314d4553;
// DHT22 needs at least two seconds between fresh sensor reads.
constexpr uint32_t intervalMs = 2000;
DHT sensor(4, DHT22);
struct Header { uint32_t magic, idHigh, idLow; };
struct Sample { uint32_t boot, uptime, sequence; float temperature, humidity; uint32_t crc; };
static_assert(sizeof(Header) == 12 && sizeof(Sample) == 24, "Unexpected SD record layout");
struct Chunk { uint16_t size; char data[512]; };
QueueHandle_t incoming;
BLECharacteristic *tx;
BLE2902 *subscription;
std::atomic<bool> connected{false}, changed{false}, overflow{false};
char node[24], logId[32];
const char *sdStatus = "missing";
const char *sensorStatus = "unknown";
uint32_t lastSequence = 0;
uint32_t bootId;
uint32_t nextSample;
String command;
bool discard = false, hello = false;
struct Replay { uint32_t from, to, next; bool active; } replay{};

uint32_t crc32(const void *data, size_t size) {
  auto bytes = static_cast<const uint8_t *>(data);
  uint32_t crc = 0xffffffff;
  while (size--) {
    crc ^= *bytes++;
    for (int bit = 0; bit < 8; ++bit) crc = (crc >> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return ~crc;
}

bool readSample(uint32_t seq, Sample &sample) {
  File file = SD.open(logPath, FILE_READ);
  uint64_t offset = sizeof(Header) + uint64_t(seq - 1) * sizeof(Sample);
  return file && offset <= UINT32_MAX && file.seek(offset) &&
    file.read(reinterpret_cast<uint8_t *>(&sample), sizeof(sample)) == sizeof(sample) &&
    sample.sequence == seq && sample.crc == crc32(&sample, offsetof(Sample, crc));
}

void mountLog() {
  SPI.begin(SEM_SD_SCK, SEM_SD_MISO, SEM_SD_MOSI, SEM_SD_CS);
  if (!SD.begin(SEM_SD_CS, SPI, 4000000)) return;
  sdStatus = "error";
  Header header{logMagic, esp_random(), esp_random()};
  if (!SD.exists(logPath)) {
    File out = SD.open(logPath, FILE_WRITE);
    if (!out || out.write(reinterpret_cast<const uint8_t *>(&header), sizeof(header)) != sizeof(header)) return;
    out.flush();
    out.close();
  }
  File file = SD.open(logPath, FILE_READ);
  if (!file || file.read(reinterpret_cast<uint8_t *>(&header), sizeof(header)) != sizeof(header) ||
      header.magic != logMagic || (file.size() - sizeof(header)) % sizeof(Sample)) return;
  lastSequence = (file.size() - sizeof(header)) / sizeof(Sample);
  file.close();
  snprintf(logId, sizeof(logId), "sd-%08lx%08lx", (unsigned long)header.idHigh, (unsigned long)header.idLow);
  Sample last{};
  if (lastSequence && !readSample(lastSequence, last)) return;
  sdStatus = "ready";
}

cJSON *message(const char *type) {
  auto *json = cJSON_CreateObject();
  cJSON_AddNumberToObject(json, "protocolVersion", 1);
  cJSON_AddStringToObject(json, "type", type);
  cJSON_AddStringToObject(json, "nodeId", node);
  cJSON_AddStringToObject(json, "logId", logId);
  return json;
}

void notify(cJSON *json) {
  if (connected && subscription->getNotifications()) {
    char *body = cJSON_PrintUnformatted(json);
    if (body) {
      unsigned char encoded[1000];
      size_t length = 0;
      if (!mbedtls_base64_encode(encoded, sizeof(encoded), &length,
          reinterpret_cast<const unsigned char *>(body), strlen(body))) {
        char prefix[16];
        snprintf(prefix, sizeof(prefix), "SEM1|%08lx|", (unsigned long)crc32(body, strlen(body)));
        String frame = String(prefix) + reinterpret_cast<const char *>(encoded) + "\n";
        for (size_t i = 0; i < frame.length() && connected && !changed; i += 20) {
          tx->setValue(reinterpret_cast<const uint8_t *>(frame.c_str() + i), min(size_t(20), frame.length() - i));
          tx->notify();
          delay(5);
        }
      }
      cJSON_free(body);
    }
  }
  cJSON_Delete(json);
}

void summarize() {
  auto *json = message("SUMMARY");
  cJSON_AddNumberToObject(json, "firstSequence", 1);
  if (lastSequence) cJSON_AddNumberToObject(json, "lastSequence", lastSequence);
  else cJSON_AddNullToObject(json, "lastSequence");
  cJSON_AddStringToObject(json, "sdStatus", sdStatus);
  cJSON_AddStringToObject(json, "sensorStatus", sensorStatus);
  notify(json);
}

void addMetric(cJSON *metrics, const char *key, float value, const char *unit) {
  auto *metric = cJSON_CreateObject();
  cJSON_AddItemToArray(metrics, metric);
  cJSON_AddStringToObject(metric, "sensorId", "environment-01");
  cJSON_AddStringToObject(metric, "key", key);
  cJSON_AddNumberToObject(metric, "value", value);
  cJSON_AddStringToObject(metric, "unit", unit);
  cJSON_AddStringToObject(metric, "quality", "valid");
}

void sendRecord(const Sample &sample, const char *type) {
  auto *json = message(type);
  char boot[16];
  snprintf(boot, sizeof(boot), "%08lx", (unsigned long)sample.boot);
  cJSON_AddStringToObject(json, "bootId", boot);
  cJSON_AddNumberToObject(json, "sequence", sample.sequence);
  cJSON_AddNumberToObject(json, "uptimeMs", sample.uptime);
  cJSON_AddNullToObject(json, "measuredAtMs");
  cJSON_AddStringToObject(json, "timeQuality", "unknown");
  cJSON_AddStringToObject(json, "storageStatus", "sd-confirmed");
  auto *metrics = cJSON_AddArrayToObject(json, "metrics");
  addMetric(metrics, "temperature", sample.temperature, "C");
  addMetric(metrics, "humidity", sample.humidity, "%");
  notify(json);
}

void acquire() {
  float temperature = sensor.readTemperature(), humidity = sensor.readHumidity();
  const char *previousSensor = sensorStatus;
  const char *previousSd = sdStatus;
  sensorStatus = isfinite(temperature) && isfinite(humidity) && humidity >= 0 && humidity <= 100 ? "ok" : "error";
  if (!strcmp(sensorStatus, "ok") && !strcmp(sdStatus, "ready")) {
    Sample sample{bootId, millis(), lastSequence + 1, temperature, humidity, 0};
    sample.crc = crc32(&sample, offsetof(Sample, crc));
    File file = SD.open(logPath, FILE_APPEND);
    bool written = file && file.write(reinterpret_cast<const uint8_t *>(&sample), sizeof(sample)) == sizeof(sample);
    if (file) { file.flush(); file.close(); }
    Sample readback{};
    if (written && readSample(sample.sequence, readback) && !memcmp(&sample, &readback, sizeof(sample))) {
      lastSequence = sample.sequence;
      Serial.printf("SD readback #%lu: %.2f C, %.2f %%\n", (unsigned long)lastSequence, temperature, humidity);
      if (hello) sendRecord(readback, "LIVE_RECORD");
    } else sdStatus = "error";
  }
  if (strcmp(previousSd, sdStatus) || strcmp(previousSensor, sensorStatus)) {
    Serial.printf("SD: %s, sensor: %s\n", sdStatus, sensorStatus);
    if (hello) summarize();
  }
}

bool matches(cJSON *json, const char *key, const char *expected) {
  auto *value = cJSON_GetStringValue(cJSON_GetObjectItemCaseSensitive(json, key));
  return value && !strcmp(value, expected);
}

void handleCommand() {
  if (!command.startsWith("SEM1|") || command.length() < 15 || command[13] != '|') return;
  char *end;
  String checksum = command.substring(5, 13);
  uint32_t expected = strtoul(checksum.c_str(), &end, 16);
  if (end != checksum.c_str() + 8) return;
  unsigned char decoded[513];
  size_t size = 0;
  if (mbedtls_base64_decode(decoded, sizeof(decoded) - 1, &size,
      reinterpret_cast<const unsigned char *>(command.c_str() + 14), command.length() - 14) ||
      expected != crc32(decoded, size)) return;
  decoded[size] = 0;
  auto *json = cJSON_ParseWithLengthOpts(reinterpret_cast<const char *>(decoded), size + 1, nullptr, true);
  if (!json) return;
  if (cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "protocolVersion")) == 1) {
    if (matches(json, "type", "HELLO")) {
      hello = true;
      summarize();
    } else if (hello && matches(json, "nodeId", node) && matches(json, "logId", logId)) {
      if (matches(json, "type", "HISTORY_REQUEST")) {
        double from = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "fromSequence"));
        double to = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "toSequence"));
        if (from >= 1 && to >= from && to < UINT32_MAX && to - from < 50 && floor(from) == from && floor(to) == to)
          replay = {uint32_t(from), uint32_t(to), uint32_t(from), true};
      }
      // ACK is deliberately non-destructive: SD remains the source for replay.
    }
  }
  cJSON_Delete(json);
}

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *) override { changed = true; connected = true; }
  void onDisconnect(BLEServer *) override { connected = false; changed = true; }
};
class RxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *characteristic) override {
    const String bytes = characteristic->getValue();
    Chunk chunk{};
    if (bytes.length() > sizeof(chunk.data)) { overflow = true; return; }
    chunk.size = bytes.length();
    memcpy(chunk.data, bytes.c_str(), chunk.size);
    if (xQueueSend(incoming, &chunk, 0) != pdTRUE) overflow = true;
  }
};
}

void setup() {
  Serial.begin(115200);
  bootId = esp_random();
  snprintf(node, sizeof(node), "sem-%012llx", (unsigned long long)ESP.getEfuseMac());
  strcpy(logId, "sd-unavailable");
  command.reserve(700);
  sensor.begin();
  mountLog();
  Serial.printf("SEM node %s, log %s, SD %s, records %lu\n", node, logId, sdStatus, (unsigned long)lastSequence);
  incoming = xQueueCreate(16, sizeof(Chunk));
  BLEDevice::init("SEM SD Node");
  auto *server = BLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  auto *service = server->createService(serviceId);
  tx = service->createCharacteristic(txId, BLECharacteristic::PROPERTY_NOTIFY);
  subscription = new BLE2902();
  tx->addDescriptor(subscription);
  service->createCharacteristic(rxId, BLECharacteristic::PROPERTY_WRITE)->setCallbacks(new RxCallbacks());
  service->start();
  BLEDevice::getAdvertising()->addServiceUUID(serviceId);
  BLEDevice::getAdvertising()->setScanResponse(true);
  BLEDevice::startAdvertising();
  nextSample = millis() + intervalMs;
}

void loop() {
  if (changed.exchange(false)) {
    hello = false;
    replay.active = false;
    command = "";
    discard = false;
    if (!connected) { xQueueReset(incoming); BLEDevice::startAdvertising(); }
  }
  if (overflow.exchange(false)) { command = ""; discard = true; }
  Chunk chunk;
  while (connected && !changed && xQueueReceive(incoming, &chunk, 0) == pdTRUE) {
    for (uint16_t i = 0; i < chunk.size; ++i) {
      char c = chunk.data[i];
      if (c == '\n') {
        if (!discard) handleCommand();
        command = "";
        discard = false;
      } else if (!discard) {
        if (command.length() >= 700 || !c) { command = ""; discard = true; }
        else command += c;
      }
    }
  }
  if (int32_t(millis() - nextSample) >= 0) {
    acquire();
    nextSample = millis() + intervalMs;
  }
  if (replay.active && hello && connected) {
    if (replay.next <= replay.to && replay.next <= lastSequence && !strcmp(sdStatus, "ready")) {
      Sample sample{};
      if (readSample(replay.next++, sample)) sendRecord(sample, "HISTORY_RECORD");
      else { sdStatus = "error"; summarize(); }
    } else {
      auto *json = message("HISTORY_END");
      cJSON_AddNumberToObject(json, "fromSequence", replay.from);
      cJSON_AddNumberToObject(json, "toSequence", replay.to);
      notify(json);
      replay.active = false;
    }
  }
  delay(5);
}

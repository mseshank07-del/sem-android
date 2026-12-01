#include <Arduino.h>
#include <BLE2902.h>
#include <BLEDevice.h>
#ifdef SEM_RELAY_GPIO
#include <BLESecurity.h>
#include <driver/gpio.h>
#if !defined(SEM_ENERGY_NODE) || !defined(SEM_RELAY_ACTIVE_LEVEL)
#error "Relay control requires the energy build and a bench-verified active level."
#endif
static_assert(SEM_RELAY_ACTIVE_LEVEL == 0 || SEM_RELAY_ACTIVE_LEVEL == 1, "Invalid relay polarity");
static_assert(GPIO_IS_VALID_OUTPUT_GPIO(SEM_RELAY_GPIO), "Relay pin must support output");
static_assert(SEM_RELAY_GPIO != SEM_PZEM_RX && SEM_RELAY_GPIO != SEM_PZEM_TX &&
              SEM_RELAY_GPIO != SEM_SD_CS && SEM_RELAY_GPIO != SEM_SD_SCK &&
              SEM_RELAY_GPIO != SEM_SD_MISO && SEM_RELAY_GPIO != SEM_SD_MOSI, "Relay pin overlaps another device");
#endif
#ifdef SEM_ENERGY_NODE
#include <PZEM004Tv30.h>
#include <esp_timer.h>
#else
#include <DHT.h>
#endif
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
struct Header { uint32_t magic, idHigh, idLow; };
struct EnvironmentSample { uint32_t boot, uptime, sequence; float temperature, humidity; uint32_t crc; };
static_assert(sizeof(Header) == 12 && sizeof(EnvironmentSample) == 24, "Unexpected legacy SD record layout");
struct Log {
  const char *path;
  uint32_t magic;
  const char *prefix;
  char id[32] = "sd-unavailable";
  const char *status = "missing";
  uint32_t last = 0;
};
Log environmentLog{"/sem-v1.bin", 0x314d4553, "sd"};
#ifdef SEM_ENERGY_NODE
#if !defined(SEM_PZEM_RX) || !defined(SEM_PZEM_TX)
#error "Provide the verified SEM_PZEM_RX and SEM_PZEM_TX UART pins."
#endif
static_assert(SEM_PZEM_RX != SEM_PZEM_TX &&
              SEM_PZEM_RX != SEM_SD_CS && SEM_PZEM_TX != SEM_SD_CS &&
              SEM_PZEM_RX != SEM_SD_MOSI && SEM_PZEM_TX != SEM_SD_MOSI &&
              SEM_PZEM_RX != SEM_SD_MISO && SEM_PZEM_TX != SEM_SD_MISO &&
              SEM_PZEM_RX != SEM_SD_SCK && SEM_PZEM_TX != SEM_SD_SCK, "PZEM and SD pins overlap");
struct EnergySample {
  uint32_t boot, uptime, sequence, measuredSeconds, measuredMillis;
  float voltage, current, frequency, power, energy, factor;
  uint32_t crc;
};
static_assert(sizeof(EnergySample) == 48, "Unexpected electrical SD record layout");
Log activeLog{"/sem-energy-v1.bin", 0x31454d53, "sd-energy"};
using Sample = EnergySample;
constexpr uint32_t intervalMs = 1000;
PZEM004Tv30 *meter;
uint64_t epochAtBootMs = 0;
#else
Log &activeLog = environmentLog;
using Sample = EnvironmentSample;
// DHT22 needs at least two seconds between fresh sensor reads.
constexpr uint32_t intervalMs = 2000;
DHT sensor(4, DHT22);
#endif
struct Chunk { uint16_t size; char data[512]; };
QueueHandle_t incoming;
BLECharacteristic *tx;
BLE2902 *subscription;
std::atomic<bool> connected{false}, changed{false}, overflow{false};
char node[24];
const char *sensorStatus = "unknown";
uint32_t bootId;
uint32_t nextSample;
uint32_t nextMountRetry;
bool retryMount = false;
#ifdef SEM_RELAY_GPIO
bool relayOn = false;
bool relayStateDirty = false;
uint32_t lastRelayCommand = 0;
char relaySession[17];
const char *relayTrip = nullptr;
uint32_t lastValidMeterAt = 0;
#if !defined(SEM_SAFE_MIN_V) || !defined(SEM_SAFE_MAX_V) || !defined(SEM_SAFE_MIN_HZ) || \
    !defined(SEM_SAFE_MAX_HZ) || !defined(SEM_SAFE_MAX_A) || !defined(SEM_SAFE_MAX_W)
#error "Relay builds require voltage, frequency, current and power safety limits."
#endif
static_assert(SEM_SAFE_MIN_V > 0 && SEM_SAFE_MAX_V > SEM_SAFE_MIN_V, "Invalid safe voltage range");
static_assert(SEM_SAFE_MIN_HZ > 0 && SEM_SAFE_MAX_HZ > SEM_SAFE_MIN_HZ, "Invalid safe frequency range");
static_assert(SEM_SAFE_MAX_A > 0 && SEM_SAFE_MAX_W > 0, "Invalid safe load limits");
#if defined(SEM_LOAD_OFF_W) != defined(SEM_LOAD_ON_W)
#error "Provide both measured load thresholds or neither."
#endif
#if defined(SEM_LOAD_ON_W)
static_assert(SEM_LOAD_OFF_W >= 0 && SEM_LOAD_ON_W > SEM_LOAD_OFF_W, "Invalid calibrated load thresholds");
#endif
#endif
String command;
bool discard = false, hello = false;
struct Replay { uint32_t from, to, next; Log *log; } replay{};

uint32_t crc32(const void *data, size_t size) {
  auto bytes = static_cast<const uint8_t *>(data);
  uint32_t crc = 0xffffffff;
  while (size--) {
    crc ^= *bytes++;
    for (int bit = 0; bit < 8; ++bit) crc = (crc >> 1) ^ ((crc & 1) ? 0xedb88320 : 0);
  }
  return ~crc;
}

template <typename Record>
bool readSample(const Log &log, uint32_t seq, Record &sample) {
  if (!seq) return false;
  File file = SD.open(log.path, FILE_READ);
  uint64_t offset = sizeof(Header) + uint64_t(seq - 1) * sizeof(Record);
  return file && offset <= UINT32_MAX && file.seek(offset) &&
    file.read(reinterpret_cast<uint8_t *>(&sample), sizeof(sample)) == sizeof(sample) &&
    sample.sequence == seq && sample.crc == crc32(&sample, offsetof(Record, crc));
}

template <typename Record>
bool mountLog(Log &log, bool create) {
  log.status = "error";
  Header header{log.magic, esp_random(), esp_random()};
  if (!SD.exists(log.path)) {
    if (!create) return true;
    File out = SD.open(log.path, FILE_APPEND);
    if (!out || out.size() != 0 || out.write(reinterpret_cast<const uint8_t *>(&header), sizeof(header)) != sizeof(header)) return false;
    out.flush();
    out.close();
  }
  File file = SD.open(log.path, FILE_READ);
  if (!file || file.read(reinterpret_cast<uint8_t *>(&header), sizeof(header)) != sizeof(header)) return false;
  if (header.magic != log.magic || file.size() > UINT32_MAX) return true;
  const auto bytes = file.size() - sizeof(header);
  log.last = bytes / sizeof(Record);
  file.close();
  snprintf(log.id, sizeof(log.id), "%s-%08lx%08lx", log.prefix,
     (unsigned long)header.idHigh, (unsigned long)header.idLow);
  Record last{};
  const uint32_t complete = log.last;
  // An interrupted append can damage the tail. Keep the file intact and
  // bound startup work even if the entire card contains corrupt records.
  while (log.last && complete - log.last < 32 && !readSample(log, log.last, last)) --log.last;
  if (complete - log.last == 32) log.last = 0;
  if (log.last == complete && bytes % sizeof(Record) == 0) log.status = "ready";
  return true;
}

cJSON *message(const char *type, const Log &log) {
  auto *json = cJSON_CreateObject();
  cJSON_AddNumberToObject(json, "protocolVersion", 1);
  cJSON_AddStringToObject(json, "type", type);
  cJSON_AddStringToObject(json, "nodeId", node);
  cJSON_AddStringToObject(json, "logId", log.id);
  return json;
}

void notify(cJSON *json) {
  if (connected && subscription->getNotifications()) {
    char *body = cJSON_PrintUnformatted(json);
    if (body) {
      unsigned char encoded[1536];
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
      } else Serial.println("SEM frame exceeds BLE encoder capacity");
      cJSON_free(body);
    }
  }
  cJSON_Delete(json);
}

void summarize(const Log &log) {
  auto *json = message("SUMMARY", log);
  cJSON_AddNumberToObject(json, "firstSequence", 1);
  if (log.last) cJSON_AddNumberToObject(json, "lastSequence", log.last);
  else cJSON_AddNullToObject(json, "lastSequence");
  cJSON_AddStringToObject(json, "sdStatus", log.status);
  cJSON_AddBoolToObject(json, "historyReadable", log.last > 0);
  cJSON_AddStringToObject(json, "sensorStatus", &log == &activeLog ? sensorStatus : "unknown");
#ifdef SEM_ENERGY_NODE
  if (&log == &activeLog) cJSON_AddStringToObject(json, "profile", "energy");
#endif
  notify(json);
}

void mountStorage() {
  if (!SD.begin(SEM_SD_CS, SPI, 4000000)) {
    retryMount = true;
    return;
  }
  retryMount = false;
#ifdef SEM_ENERGY_NODE
  environmentLog = Log{"/sem-v1.bin", 0x314d4553, "sd"};
  if (SD.exists(environmentLog.path)) mountLog<EnvironmentSample>(environmentLog, false);
  activeLog = Log{"/sem-energy-v1.bin", 0x31454d53, "sd-energy"};
#else
  activeLog = Log{"/sem-v1.bin", 0x314d4553, "sd"};
#endif
  retryMount = !mountLog<Sample>(activeLog, true);
}

void addMetric(cJSON *metrics, const char *sensorId, const char *key, float value, const char *unit) {
  auto *metric = cJSON_CreateObject();
  cJSON_AddItemToArray(metrics, metric);
  cJSON_AddStringToObject(metric, "sensorId", sensorId);
  cJSON_AddStringToObject(metric, "key", key);
  cJSON_AddNumberToObject(metric, "value", value);
  cJSON_AddStringToObject(metric, "unit", unit);
  cJSON_AddStringToObject(metric, "quality", "valid");
}

template <typename Record>
cJSON *recordMessage(const Log &log, const Record &sample, const char *type, uint64_t measuredAtMs = 0) {
  auto *json = message(type, log);
  char boot[16];
  snprintf(boot, sizeof(boot), "%08lx", (unsigned long)sample.boot);
  cJSON_AddStringToObject(json, "bootId", boot);
  cJSON_AddNumberToObject(json, "sequence", sample.sequence);
  cJSON_AddNumberToObject(json, "uptimeMs", sample.uptime);
  if (measuredAtMs) cJSON_AddNumberToObject(json, "measuredAtMs", measuredAtMs);
  else cJSON_AddNullToObject(json, "measuredAtMs");
  cJSON_AddStringToObject(json, "timeQuality", measuredAtMs ? "phone-synchronised" : "unknown");
  cJSON_AddStringToObject(json, "storageStatus", "sd-confirmed");
  return json;
}

void sendRecord(const Log &log, const EnvironmentSample &sample, const char *type) {
  auto *json = recordMessage(log, sample, type);
  auto *metrics = cJSON_AddArrayToObject(json, "metrics");
  addMetric(metrics, "environment-01", "temperature", sample.temperature, "C");
  addMetric(metrics, "environment-01", "humidity", sample.humidity, "%");
  notify(json);
}

#ifdef SEM_ENERGY_NODE
void sendRecord(const Log &log, const EnergySample &sample, const char *type) {
  auto *json = recordMessage(log, sample, type, uint64_t(sample.measuredSeconds) * 1000 + sample.measuredMillis);
  auto *metrics = cJSON_AddArrayToObject(json, "metrics");
  addMetric(metrics, "pzem-01", "voltage", sample.voltage, "V");
  addMetric(metrics, "pzem-01", "current", sample.current, "A");
  addMetric(metrics, "pzem-01", "frequency", sample.frequency, "Hz");
  addMetric(metrics, "pzem-01", "active_power", sample.power, "W");
  addMetric(metrics, "pzem-01", "energy_total", sample.energy, "kWh");
  addMetric(metrics, "pzem-01", "power_factor", sample.factor, "1");
  notify(json);
}

bool readMeter(EnergySample &sample) {
  sample.voltage = meter->voltage();
  // A failed first query must not be followed by getters that might retrieve another sample.
  if (!isfinite(sample.voltage)) return false;
  sample.current = meter->current();
  sample.frequency = meter->frequency();
  sample.power = meter->power();
  sample.energy = meter->energy();
  sample.factor = meter->pf();
  const uint64_t uptime = esp_timer_get_time() / 1000;
  const uint64_t measured = epochAtBootMs ? epochAtBootMs + uptime : 0;
  sample.measuredSeconds = measured / 1000;
  sample.measuredMillis = measured % 1000;
  return isfinite(sample.current) && isfinite(sample.frequency) && isfinite(sample.power) &&
         isfinite(sample.energy) && isfinite(sample.factor);
}

#ifdef SEM_RELAY_GPIO
const char *unsafeReason(const EnergySample &sample) {
  if (sample.voltage < SEM_SAFE_MIN_V || sample.voltage > SEM_SAFE_MAX_V) return "unsafe-voltage";
  if (sample.frequency < SEM_SAFE_MIN_HZ || sample.frequency > SEM_SAFE_MAX_HZ) return "unsafe-frequency";
  if (sample.current > SEM_SAFE_MAX_A) return "over-current";
  if (sample.power > SEM_SAFE_MAX_W) return "over-power";
  return nullptr;
}

void forceRelayOff(const char *reason) {
  gpio_set_level(gpio_num_t(SEM_RELAY_GPIO), !SEM_RELAY_ACTIVE_LEVEL);
  relayOn = false;
  relayTrip = reason;
  relayStateDirty = true;
  Serial.printf("Relay safety OFF: %s\n", reason);
}
#endif
#endif

void acquire() {
  Sample sample{};
#ifdef SEM_ENERGY_NODE
  const bool valid = readMeter(sample);
#ifdef SEM_RELAY_GPIO
  lastValidMeterAt = valid ? millis() : 0;
  if (relayOn) {
    if (!valid) forceRelayOff("meter-unavailable");
    else if (const char *reason = unsafeReason(sample)) forceRelayOff(reason);
  }
#endif
#else
  sample.temperature = sensor.readTemperature();
  sample.humidity = sensor.readHumidity();
  const bool valid = isfinite(sample.temperature) && isfinite(sample.humidity) &&
                     sample.humidity >= 0 && sample.humidity <= 100;
#endif
  const char *previousSensor = sensorStatus;
  const char *previousSd = activeLog.status;
  sensorStatus = valid ? "ok" : "error";
  if (valid && !strcmp(activeLog.status, "ready")) {
    sample.boot = bootId;
    sample.uptime = millis();
    sample.sequence = activeLog.last + 1;
    sample.crc = crc32(&sample, offsetof(Sample, crc));
    const uint64_t endOffset = sizeof(Header) + uint64_t(sample.sequence) * sizeof(Sample);
    File file = endOffset <= UINT32_MAX ? SD.open(activeLog.path, FILE_APPEND) : File{};
    bool written = file && file.write(reinterpret_cast<const uint8_t *>(&sample), sizeof(sample)) == sizeof(sample);
    if (file) { file.flush(); file.close(); }
    Sample readback{};
    if (written && readSample(activeLog, sample.sequence, readback) && !memcmp(&sample, &readback, sizeof(sample))) {
      activeLog.last = sample.sequence;
#ifdef SEM_ENERGY_NODE
      Serial.printf("SD #%lu: %.1f V, %.3f A, %.1f Hz, %.1f W, %.3f kWh\n",
         (unsigned long)activeLog.last, readback.voltage, readback.current, readback.frequency, readback.power, readback.energy);
#else
      Serial.printf("SD #%lu: %.2f C, %.2f %%\n", (unsigned long)activeLog.last, readback.temperature, readback.humidity);
#endif
      if (hello) sendRecord(activeLog, readback, "LIVE_RECORD");
    } else {
      activeLog.status = "error";
      // A full or structurally damaged card must not be rewritten. A transient
      // I/O error may recover when the card is remounted.
      retryMount = endOffset <= UINT32_MAX;
      nextMountRetry = millis() + 5000;
    }
  }
  if (strcmp(previousSd, activeLog.status) || strcmp(previousSensor, sensorStatus)) {
    Serial.printf("SD: %s, sensor: %s\n", activeLog.status, sensorStatus);
    if (hello) summarize(activeLog);
  }
}

bool matches(cJSON *json, const char *key, const char *expected) {
  auto *value = cJSON_GetStringValue(cJSON_GetObjectItemCaseSensitive(json, key));
  return value && !strcmp(value, expected);
}

#ifdef SEM_RELAY_GPIO
void reportRelay(uint32_t commandId = 0) {
  auto *json = message("RELAY_STATE", activeLog);
  cJSON_AddStringToObject(json, "session", relaySession);
  cJSON_AddNumberToObject(json, "commandId", commandId);
  cJSON_AddBoolToObject(json, "applied", relayOn);
  cJSON_AddNumberToObject(json, "afterSequence", activeLog.last);
  cJSON_AddNumberToObject(json, "safeMinVoltage", SEM_SAFE_MIN_V);
  cJSON_AddNumberToObject(json, "safeMaxVoltage", SEM_SAFE_MAX_V);
  cJSON_AddNumberToObject(json, "safeMinFrequency", SEM_SAFE_MIN_HZ);
  cJSON_AddNumberToObject(json, "safeMaxFrequency", SEM_SAFE_MAX_HZ);
  cJSON_AddNumberToObject(json, "safeMaxCurrent", SEM_SAFE_MAX_A);
  cJSON_AddNumberToObject(json, "safeMaxPower", SEM_SAFE_MAX_W);
  if (relayTrip) cJSON_AddStringToObject(json, "safetyTrip", relayTrip);
#ifdef SEM_LOAD_ON_W
  cJSON_AddNumberToObject(json, "loadOffWatts", SEM_LOAD_OFF_W);
  cJSON_AddNumberToObject(json, "loadOnWatts", SEM_LOAD_ON_W);
#endif
  notify(json);
}

void setRelay(cJSON *json) {
  // RX is protected by authenticated BLE encryption. Session and increasing
  // command IDs also prevent an old request from executing on a later link.
  if (!matches(json, "session", relaySession)) return;
  auto *desired = cJSON_GetObjectItemCaseSensitive(json, "desired");
  double id = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "commandId"));
  if (!cJSON_IsBool(desired) || id < 1 || id > UINT32_MAX || floor(id) != id || id < lastRelayCommand) return;
  if (id > lastRelayCommand) {
    const bool requested = cJSON_IsTrue(desired);
    if (requested) {
      EnergySample latest{};
      if (strcmp(sensorStatus, "ok") || !lastValidMeterAt || millis() - lastValidMeterAt > 2500 ||
          !readSample(activeLog, activeLog.last, latest)) {
        relayTrip = "meter-unavailable";
        lastRelayCommand = uint32_t(id);
        reportRelay(lastRelayCommand);
        return;
      }
      if (const char *reason = unsafeReason(latest)) {
        relayTrip = reason;
        lastRelayCommand = uint32_t(id);
        reportRelay(lastRelayCommand);
        return;
      }
    }
    if (gpio_set_level(gpio_num_t(SEM_RELAY_GPIO), requested ? SEM_RELAY_ACTIVE_LEVEL : !SEM_RELAY_ACTIVE_LEVEL) != ESP_OK)
      return;
    relayOn = requested;
    relayTrip = nullptr;
    relayStateDirty = false;
    lastRelayCommand = uint32_t(id);
  }
  reportRelay(lastRelayCommand);
}
#endif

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
#ifdef SEM_ENERGY_NODE
      const double epoch = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "phoneTimeMs"));
      const uint64_t uptime = esp_timer_get_time() / 1000;
      if (!epochAtBootMs && epoch >= 1700000000000.0 && epoch < 4102444800000.0 && epoch > uptime)
        epochAtBootMs = uint64_t(epoch) - uptime;
#endif
      hello = true;
      if (&environmentLog != &activeLog && strcmp(environmentLog.id, "sd-unavailable")) summarize(environmentLog);
      summarize(activeLog);
#ifdef SEM_RELAY_GPIO
      reportRelay();
    } else if (hello && matches(json, "nodeId", node) && matches(json, "type", "GET_RELAY_STATE")) {
      reportRelay();
    } else if (hello && matches(json, "nodeId", node) && matches(json, "type", "SET_RELAY")) {
      setRelay(json);
#endif
    } else if (hello && matches(json, "nodeId", node) && matches(json, "type", "HISTORY_REQUEST")) {
      Log *log = matches(json, "logId", activeLog.id) ? &activeLog : nullptr;
      if (!log && matches(json, "logId", environmentLog.id)) log = &environmentLog;
      if (log && log->last) {
        double from = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "fromSequence"));
        double to = cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(json, "toSequence"));
        if (from >= 1 && to >= from && to < UINT32_MAX && to - from < 50 && floor(from) == from && floor(to) == to)
          replay = {uint32_t(from), uint32_t(to), uint32_t(from), log};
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
#ifdef SEM_RELAY_GPIO
  // Preload the inactive latch before enabling output. The relay circuit
  // also needs an inactive hardware bias while the ESP32 is held in reset.
  gpio_set_level(gpio_num_t(SEM_RELAY_GPIO), !SEM_RELAY_ACTIVE_LEVEL);
  gpio_set_direction(gpio_num_t(SEM_RELAY_GPIO), GPIO_MODE_OUTPUT);
#endif
  Serial.begin(115200);
  bootId = esp_random();
  snprintf(node, sizeof(node), "sem-%012llx", (unsigned long long)ESP.getEfuseMac());
  command.reserve(700);
#ifdef SEM_ENERGY_NODE
  static PZEM004Tv30 pzem(Serial2, SEM_PZEM_RX, SEM_PZEM_TX);
  meter = &pzem;
#else
  sensor.begin();
#endif
  SPI.begin(SEM_SD_SCK, SEM_SD_MISO, SEM_SD_MOSI, SEM_SD_CS);
  mountStorage();
  nextMountRetry = millis() + 5000;
  Serial.printf("SEM node %s, log %s, SD %s, records %lu\n", node, activeLog.id, activeLog.status, (unsigned long)activeLog.last);
  incoming = xQueueCreate(16, sizeof(Chunk));
#ifdef SEM_ENERGY_NODE
  BLEDevice::init("SEM Energy Node");
#else
  BLEDevice::init("SEM SD Node");
#endif
  auto *server = BLEDevice::createServer();
  server->setCallbacks(new ServerCallbacks());
  auto *service = server->createService(serviceId);
  tx = service->createCharacteristic(txId, BLECharacteristic::PROPERTY_NOTIFY);
  subscription = new BLE2902();
  tx->addDescriptor(subscription);
  uint32_t writeProperties = BLECharacteristic::PROPERTY_WRITE;
#if defined(SEM_RELAY_GPIO) && defined(CONFIG_NIMBLE_ENABLED)
  writeProperties |= BLECharacteristic::PROPERTY_WRITE_ENC | BLECharacteristic::PROPERTY_WRITE_AUTHEN;
#endif
  auto *rx = service->createCharacteristic(rxId, writeProperties);
#ifdef SEM_RELAY_GPIO
  BLESecurity::setAuthenticationMode(true, true, true);
  BLESecurity::setCapability(ESP_IO_CAP_OUT);
  const auto passkey = esp_random() % 900000 + 100000;
  BLESecurity::setPassKey(true, passkey);
#if defined(CONFIG_BLUEDROID_ENABLED)
  BLESecurity::setEncryptionLevel(ESP_BLE_SEC_ENCRYPT_MITM);
  rx->setAccessPermissions(ESP_GATT_PERM_WRITE_ENC_MITM);
#endif
  Serial.printf("Local BLE pairing PIN for this boot: %06lu\n", (unsigned long)passkey);
#endif
  rx->setCallbacks(new RxCallbacks());
  service->start();
  BLEDevice::getAdvertising()->addServiceUUID(serviceId);
  BLEDevice::getAdvertising()->setScanResponse(true);
  BLEDevice::startAdvertising();
  nextSample = millis() + intervalMs;
}

void loop() {
  if (changed.exchange(false)) {
    hello = false;
    replay.log = nullptr;
    command = "";
    discard = false;
#ifdef SEM_RELAY_GPIO
    snprintf(relaySession, sizeof(relaySession), "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
    lastRelayCommand = 0;
#endif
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
#ifdef SEM_RELAY_GPIO
    if (relayStateDirty && hello && connected) {
      relayStateDirty = false;
      reportRelay();
    }
#endif
    nextSample = millis() + intervalMs;
  }
  if (retryMount && !replay.log && int32_t(millis() - nextMountRetry) >= 0) {
    nextMountRetry = millis() + 5000;
    SD.end();
    mountStorage();
    if (hello && !retryMount) {
      if (&environmentLog != &activeLog && strcmp(environmentLog.id, "sd-unavailable")) summarize(environmentLog);
      summarize(activeLog);
    }
  }
  if (replay.log && hello && connected) {
    auto &log = *replay.log;
    if (replay.next <= replay.to && replay.next <= log.last) {
      bool sent = false;
#ifdef SEM_ENERGY_NODE
      if (&log == &environmentLog) {
        EnvironmentSample sample{};
        sent = readSample(log, replay.next, sample);
        if (sent) sendRecord(log, sample, "HISTORY_RECORD");
      } else
#endif
      {
        Sample sample{};
        sent = readSample(log, replay.next, sample);
        if (sent) sendRecord(log, sample, "HISTORY_RECORD");
      }
      if (sent) ++replay.next;
      else {
        auto *gap = message("HISTORY_GAP", log);
        cJSON_AddNumberToObject(gap, "sequence", replay.next++);
        notify(gap);
      }
    } else {
      auto *json = message("HISTORY_END", log);
      cJSON_AddNumberToObject(json, "fromSequence", replay.from);
      cJSON_AddNumberToObject(json, "toSequence", replay.to);
      notify(json);
      replay.log = nullptr;
    }
  }
  delay(5);
}

// One status letter per line at 115200 baud, repeated by the USB bridge.
constexpr unsigned long bridgeTimeout = 14000;
char status = 'U';
char pending = '\0';
unsigned long receivedAt = 0;
unsigned long patternStarted = 0;

void setStatus(char next, unsigned long now) {
  if (next != status) {
    status = next;
    patternStarted = now;
  }
}

bool lightOn(unsigned long elapsed) {
  const unsigned long pulse = elapsed % 2000;
  switch (status) {
    case 'I': return false;                       // Idle
    case 'A': return true;                        // Preparing or printing
    case 'E': return elapsed % 300 < 150;         // Error
    case 'F': return pulse < 650;                 // Finished
    case 'P': return pulse < 120 || (pulse >= 240 && pulse < 360);
    case 'U': return pulse < 100 || (pulse >= 200 && pulse < 300) ||
                     (pulse >= 400 && pulse < 500);
    default: return false;
  }
}

void setup() {
  digitalWrite(LED_BUILTIN, LED_BUILTIN_INACTIVE);
  pinMode(LED_BUILTIN, OUTPUT);
  Serial.begin(115200);
}

void loop() {
  const unsigned long now = millis();
  while (Serial.available()) {
    const char byte = Serial.read();
    if (byte == '\n') {
      if (pending != '\0' && pending != '!') {
        setStatus(pending, now);
        receivedAt = now;
        Serial.println(status);
      }
      pending = '\0';
    } else if (pending == '\0' && byte != '\0' && strchr("IAEFPU", byte)) {
      pending = byte;
    } else {
      pending = '!';
    }
  }
  if (status != 'U' && now - receivedAt >= bridgeTimeout) {
    setStatus('U', now);
    Serial.println(status);
  }
  digitalWrite(LED_BUILTIN, lightOn(now - patternStarted) ? LED_BUILTIN_ACTIVE : LED_BUILTIN_INACTIVE);
}

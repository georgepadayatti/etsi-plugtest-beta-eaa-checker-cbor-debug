# etsi-plugtest-beta-eaa-checker-cbor-debug

## Run

```bash
mvn -q exec:java -Dexec.mainClass=com.igrant.cbordebug.Main
```

With a specific file (binary CBOR or base64/base64url text):

```bash
mvn -q exec:java -Dexec.mainClass=com.igrant.cbordebug.Main \
  -Dexec.args="MDL-EAA-1.cbor"

mvn -q exec:java -Dexec.mainClass=com.igrant.cbordebug.Main \
  -Dexec.args="MDL-EAA-1.base64.cbor"
```

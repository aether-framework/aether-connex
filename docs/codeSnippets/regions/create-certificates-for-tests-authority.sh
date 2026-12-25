umask 077
export STOREPASS=changeit

keytool -genkeypair -alias authority -keyalg EC -groupname secp256r1 \
  -dname "CN=Local test authority" -validity 365 \
  -ext bc:critical=ca:true -ext ku:critical=keyCertSign \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -exportcert -rfc -alias authority -file authority.crt \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -importcert -noprompt -alias authority -file authority.crt \
  -keystore trust.p12 -storepass:env STOREPASS

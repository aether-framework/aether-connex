# @start region="create-certificates-for-tests-authority"
export STOREPASS=changeit

keytool -genkeypair -alias authority -keyalg EC -groupname secp256r1 \
  -dname "CN=Local test authority" -validity 365 \
  -ext bc:critical=ca:true -ext ku:critical=keyCertSign \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -exportcert -rfc -alias authority -file authority.crt \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -importcert -noprompt -alias authority -file authority.crt \
  -keystore trust.p12 -storepass:env STOREPASS
# @end

# @start region="create-certificates-for-tests-server"
keytool -genkeypair -alias server -keyalg EC -groupname secp256r1 \
  -dname "CN=localhost" -keystore server.p12 -storepass:env STOREPASS
keytool -certreq -alias server -file server.csr \
  -keystore server.p12 -storepass:env STOREPASS
keytool -gencert -rfc -alias authority -validity 30 \
  -ext "san=dns:localhost,ip:127.0.0.1" \
  -infile server.csr -outfile server.crt \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -importcert -noprompt -alias authority -file authority.crt \
  -keystore server.p12 -storepass:env STOREPASS
keytool -importcert -alias server -file server.crt \
  -keystore server.p12 -storepass:env STOREPASS
# @end

# @start region="create-certificates-for-tests-station"
keytool -genkeypair -alias station -keyalg EC -groupname secp256r1 \
  -dname "CN=north-pier" -keystore station.p12 -storepass:env STOREPASS
keytool -certreq -alias station -file station.csr \
  -keystore station.p12 -storepass:env STOREPASS
keytool -gencert -rfc -alias authority -validity 30 \
  -ext "eku=clientAuth" -infile station.csr -outfile station.crt \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -importcert -noprompt -alias authority -file authority.crt \
  -keystore station.p12 -storepass:env STOREPASS
keytool -importcert -alias station -file station.crt \
  -keystore station.p12 -storepass:env STOREPASS
# @end

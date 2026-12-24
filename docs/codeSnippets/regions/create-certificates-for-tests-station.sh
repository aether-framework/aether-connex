umask 077
rm -f station.p12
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

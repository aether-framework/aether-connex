umask 077
rm -f server.p12
keytool -genkeypair -alias server -keyalg EC -groupname secp256r1 \
  -dname "CN=localhost" -keystore server.p12 -storepass:env STOREPASS
keytool -certreq -alias server -file server.csr \
  -keystore server.p12 -storepass:env STOREPASS
keytool -gencert -rfc -alias authority -validity 30 \
  -ext "san=dns:localhost,ip:127.0.0.1" -ext "eku=serverAuth" \
  -infile server.csr -outfile server.crt \
  -keystore authority.p12 -storepass:env STOREPASS
keytool -importcert -noprompt -alias authority -file authority.crt \
  -keystore server.p12 -storepass:env STOREPASS
keytool -importcert -alias server -file server.crt \
  -keystore server.p12 -storepass:env STOREPASS

#!/bin/sh
# Single-node SeaweedFS with the S3 gateway, for development only. Credentials come from the
# environment and are written to a private file inside the container.
set -eu
umask 077
cat > /tmp/s3.json <<JSON
{"identities":[{"name":"heal","credentials":[{"accessKey":"${HEAL_STORAGE_ACCESS_KEY}","secretKey":"${HEAL_STORAGE_SECRET_KEY}"}],"actions":["Read","Write","List","Tagging"]}]}
JSON
exec weed server -dir=/data -s3 -s3.config=/tmp/s3.json -s3.port=8333 -master.volumeSizeLimitMB=1024 -volume.max=0

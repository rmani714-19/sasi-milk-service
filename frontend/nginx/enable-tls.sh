#!/bin/sh
# Turns the HTTPS site on once a certificate is there. Runs at every container start.
if [ -s /etc/nginx/tls/fullchain.pem ] && [ -s /etc/nginx/tls/privkey.pem ]; then
    cp /etc/nginx/sms/https.conf /etc/nginx/conf.d/https.conf
    echo "enable-tls: certificate found, HTTPS enabled"
else
    rm -f /etc/nginx/conf.d/https.conf
    echo "enable-tls: no certificate yet, HTTPS disabled (run: ./sms cert issue)"
fi

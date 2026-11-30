#!/usr/bin/env bash
# Idempotent: creates the saga topics, their DLQs, one SCRAM user per service and the
# least-privilege ACLs from spec sections 7 and 10. Safe to rerun.
set -euo pipefail
: "${KAFKA_ORDER_SERVICE_PASSWORD:?}" "${KAFKA_INVENTORY_SERVICE_PASSWORD:?}" "${KAFKA_PAYMENT_SERVICE_PASSWORD:?}"

BIN=/opt/kafka/bin
BS=kafka:9092
CFG=/tmp/kafka/admin.properties

# kafka-init shares the image but not the broker's /tmp, so write its own admin config.
mkdir -p /tmp/kafka && umask 077
cat > "$CFG" <<PROPS
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="admin" password="${KAFKA_ADMIN_PASSWORD}";
ssl.truststore.type=PKCS12
ssl.truststore.location=/etc/kafka/certs/truststore.p12
ssl.truststore.password=${TLS_STORE_PASSWORD}
PROPS

for t in inventory.commands payment.commands order.saga-replies order.events \
         inventory.commands.dlq payment.commands.dlq order.saga-replies.dlq; do
  $BIN/kafka-topics.sh --bootstrap-server $BS --command-config $CFG \
    --create --if-not-exists --topic "$t" --partitions 6 --replication-factor 1
done

add_user() {
  $BIN/kafka-configs.sh --bootstrap-server $BS --command-config $CFG --alter \
    --entity-type users --entity-name "$1" --add-config "SCRAM-SHA-512=[password=$2]" >/dev/null
}
add_user order-service     "$KAFKA_ORDER_SERVICE_PASSWORD"
add_user inventory-service "$KAFKA_INVENTORY_SERVICE_PASSWORD"
add_user payment-service   "$KAFKA_PAYMENT_SERVICE_PASSWORD"

acl() { $BIN/kafka-acls.sh --bootstrap-server $BS --command-config $CFG --add "$@" >/dev/null; }

# order-service: sends commands and events, consumes replies.
acl --allow-principal User:order-service --operation Write --operation Describe \
    --topic inventory.commands --topic payment.commands --topic order.events --topic order.saga-replies.dlq
acl --allow-principal User:order-service --operation Read --operation Describe --topic order.saga-replies
acl --allow-principal User:order-service --operation Read --group order-service

# inventory-service: consumes its commands, sends replies.
acl --allow-principal User:inventory-service --operation Read --operation Describe --topic inventory.commands
acl --allow-principal User:inventory-service --operation Write --operation Describe \
    --topic order.saga-replies --topic inventory.commands.dlq
acl --allow-principal User:inventory-service --operation Read --group inventory-service

# payment-service: consumes its commands, sends replies.
acl --allow-principal User:payment-service --operation Read --operation Describe --topic payment.commands
acl --allow-principal User:payment-service --operation Write --operation Describe \
    --topic order.saga-replies --topic payment.commands.dlq
acl --allow-principal User:payment-service --operation Read --group payment-service

echo "Kafka topics, users and ACLs are in place:"
$BIN/kafka-acls.sh --bootstrap-server $BS --command-config $CFG --list | grep -c "principal=User:" | xargs echo "  ACL entries:"

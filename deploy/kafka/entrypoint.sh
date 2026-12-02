#!/usr/bin/env bash
# Single-node KRaft broker+controller. Every listener is TLS:
#   INTERNAL   SASL_SSL (SCRAM-SHA-512)  services inside the Compose network
#   EXTERNAL   SASL_SSL (SCRAM-SHA-512)  tools on the host via localhost:9094
#   CONTROLLER SSL with client certificates (only the broker's own cert is trusted as a client)
# There is deliberately no PLAINTEXT listener; scripts/check-no-plaintext.sh enforces it.
set -euo pipefail
: "${TLS_STORE_PASSWORD:?}" "${KAFKA_ADMIN_PASSWORD:?}"

CONF=/tmp/kafka/server.properties
mkdir -p /tmp/kafka
umask 077

cat > "$CONF" <<PROPS
node.id=1
process.roles=broker,controller
controller.quorum.voters=1@kafka:9093
controller.listener.names=CONTROLLER
listeners=INTERNAL://:9092,CONTROLLER://:9093,EXTERNAL://:9094
advertised.listeners=INTERNAL://kafka:9092,EXTERNAL://localhost:9094
listener.security.protocol.map=INTERNAL:SASL_SSL,EXTERNAL:SASL_SSL,CONTROLLER:SSL
inter.broker.listener.name=INTERNAL

sasl.enabled.mechanisms=SCRAM-SHA-512
sasl.mechanism.inter.broker.protocol=SCRAM-SHA-512
listener.name.internal.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="admin" password="${KAFKA_ADMIN_PASSWORD}";
listener.name.external.scram-sha-512.sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required;

ssl.keystore.type=PKCS12
ssl.keystore.location=/etc/kafka/certs/kafka.p12
ssl.keystore.password=${TLS_STORE_PASSWORD}
ssl.key.password=${TLS_STORE_PASSWORD}
ssl.truststore.type=PKCS12
ssl.truststore.location=/etc/kafka/certs/truststore.p12
ssl.truststore.password=${TLS_STORE_PASSWORD}
ssl.enabled.protocols=TLSv1.3
ssl.protocol=TLSv1.3
ssl.endpoint.identification.algorithm=https
listener.name.controller.ssl.client.auth=required

authorizer.class.name=org.apache.kafka.metadata.authorizer.StandardAuthorizer
allow.everyone.if.no.acl.found=false
super.users=User:admin;User:CN=kafka

auto.create.topics.enable=false
num.partitions=6
# A single node is both broker and controller and heartbeats to itself over TLS. With the
# default 9 s session, a few seconds of CPU starvation under load fenced the only broker, which
# dropped leadership of every partition and stranded a consumer group (ADR-0013).
broker.session.timeout.ms=30000
broker.heartbeat.interval.ms=3000
default.replication.factor=1
min.insync.replicas=1
offsets.topic.replication.factor=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
group.initial.rebalance.delay.ms=0
log.dirs=/var/lib/kafka/data
PROPS

# Admin client config used by the healthcheck and kafka-init.
cat > /tmp/kafka/admin.properties <<PROPS
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="admin" password="${KAFKA_ADMIN_PASSWORD}";
ssl.truststore.type=PKCS12
ssl.truststore.location=/etc/kafka/certs/truststore.p12
ssl.truststore.password=${TLS_STORE_PASSWORD}
PROPS

# SCRAM users must exist before the broker can authenticate itself, so the admin user is
# written at format time. Service users are added by kafka-init through the admin API.
if [[ ! -f /var/lib/kafka/data/meta.properties ]]; then
  /opt/kafka/bin/kafka-storage.sh format --ignore-formatted \
    --cluster-id "$(/opt/kafka/bin/kafka-storage.sh random-uuid)" \
    --config "$CONF" \
    --add-scram "SCRAM-SHA-512=[name=admin,password=${KAFKA_ADMIN_PASSWORD}]"
fi

exec /opt/kafka/bin/kafka-server-start.sh "$CONF"

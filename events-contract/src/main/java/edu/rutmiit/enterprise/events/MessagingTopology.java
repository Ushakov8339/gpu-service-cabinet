package edu.rutmiit.enterprise.events;

public final class MessagingTopology {
    public static final String DOMAIN_EXCHANGE = "gpu.events.v1";
    public static final String AUDIT_QUEUE = "gpu.audit.v1";
    public static final String AUDIT_DLQ = "gpu.audit.dlq.v1";
    public static final String AUDIT_ROUTING_PATTERN = "repair.#";

    private MessagingTopology() {
    }
}

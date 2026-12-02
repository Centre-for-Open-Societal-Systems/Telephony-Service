-- Original missed-call schema deployed before Flyway. Existing schemas baseline at V1.
CREATE TABLE IF NOT EXISTS call_event_log (
    id uuid NOT NULL PRIMARY KEY,
    call_unique_id varchar(64) NOT NULL,
    called_number varchar(32),
    caller_number varchar(32),
    context varchar(64),
    event_timestamp varchar(64),
    event_type varchar(32) NOT NULL,
    raw_headers jsonb,
    received_at timestamp(6) with time zone NOT NULL
);
CREATE TABLE IF NOT EXISTS telephony_call_lead_ingest_log (
    id uuid NOT NULL PRIMARY KEY,
    attempt_count integer NOT NULL,
    call_linked_id varchar(64),
    call_unique_id varchar(64) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    external_response_snippet varchar(2048),
    idempotency_key varchar(64) NOT NULL,
    last_error text,
    next_retry_at timestamp(6) with time zone,
    normalized_lead_payload jsonb,
    processing_status varchar(32) NOT NULL,
    raw_event_snapshot jsonb,
    sent_at timestamp(6) with time zone,
    updated_at timestamp(6) with time zone NOT NULL,
    CONSTRAINT uk_lead_ingest_idempotency_key UNIQUE(idempotency_key),
    CONSTRAINT telephony_call_lead_ingest_log_processing_status_check
      CHECK(processing_status IN ('RECEIVED','SENDING','SENT','FAILED','FAILED_RETRYABLE','FAILED_PERMANENT','SKIPPED_NO_REGISTRY_URL'))
);

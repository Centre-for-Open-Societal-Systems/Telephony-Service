-- Additive migration. Does not rewrite or delete existing missed-call leads.
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS service_id varchar(64);
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS submission_type varchar(32);
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS ivr_language varchar(16);
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS actionable boolean NOT NULL DEFAULT true;
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS audit_flag varchar(64);
ALTER TABLE call_event_log ADD COLUMN IF NOT EXISTS event_payload jsonb;
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS schema_version integer;
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS service_id varchar(64);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS submission_type varchar(32);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS ivr_language varchar(16);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS callback_reason varchar(32);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS voice_status varchar(32);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS finish_reason varchar(32);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS recording_id varchar(64);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS recording_sha256 varchar(64);
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS claim_token uuid;
ALTER TABLE telephony_call_lead_ingest_log ADD COLUMN IF NOT EXISTS claim_expires_at timestamp(6) with time zone;
ALTER TABLE telephony_call_lead_ingest_log DROP CONSTRAINT IF EXISTS telephony_call_lead_ingest_log_processing_status_check;
ALTER TABLE telephony_call_lead_ingest_log ADD CONSTRAINT telephony_call_lead_ingest_log_processing_status_check
  CHECK(processing_status IN ('RECEIVED','WAITING_FOR_RECORDING','SENDING','SENT','FAILED','FAILED_RETRYABLE','FAILED_PERMANENT','SKIPPED_NO_REGISTRY_URL'));
CREATE INDEX IF NOT EXISTS idx_lead_ingest_retry ON telephony_call_lead_ingest_log(processing_status,next_retry_at,updated_at);
CREATE INDEX IF NOT EXISTS idx_call_event_call ON call_event_log(call_unique_id,received_at);

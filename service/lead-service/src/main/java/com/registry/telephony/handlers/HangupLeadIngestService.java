package com.registry.telephony.handlers;

/** Legacy idempotency helper retained for callers migrating from the old map-based intake. */
public final class HangupLeadIngestService {
  private HangupLeadIngestService() {}

  public static String idempotencyKey(String uniqueid, String linkedid) {
    return linkedid != null && !linkedid.isBlank() ? linkedid.trim() : uniqueid.trim();
  }
}

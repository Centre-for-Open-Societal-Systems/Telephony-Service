package com.registry.telephony.features;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** The central Leads API's stored-audio receipt, with a service-specific record ID. */
public final class StoredAudioReceipt {
  private StoredAudioReceipt() {}

  public static JsonNode parse(ObjectMapper json, String body, String identifier) {
    if (body == null) return null;
    try {
      JsonNode document = json.readTree(body);
      if (document == null) return null;
      JsonNode result = document.path("result");
      boolean valid = nonblankText(result, identifier)
          && nonblankText(result, "audio_object_key")
          && nonblankText(result, "audio_url")
          && result.path("audio_size").asLong(0) > 0;
      return valid ? result : null;
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static boolean nonblankText(JsonNode node, String key) {
    JsonNode value = node.path(key);
    return value.isTextual() && !value.textValue().isBlank();
  }
}

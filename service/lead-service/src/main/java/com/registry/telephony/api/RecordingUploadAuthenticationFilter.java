package com.registry.telephony.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Authenticate before servlet multipart parsing can allocate temporary disk storage. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RecordingUploadAuthenticationFilter extends OncePerRequestFilter {
  private final String token;

  public RecordingUploadAuthenticationFilter(
      @Value("${telephony.recording-upload-token:}") String token) {
    this.token = token;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith(request.getContextPath() + "/api/v1/recordings/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (token == null || token.isBlank()) {
      response.sendError(503, "Recording upload is not configured");
      return;
    }
    String authorization = request.getHeader("Authorization");
    if (authorization == null
        || !MessageDigest.isEqual(
            ("Bearer " + token).getBytes(StandardCharsets.UTF_8),
            authorization.getBytes(StandardCharsets.UTF_8))) {
      response.sendError(401, "Recording upload authentication required");
      return;
    }
    chain.doFilter(request, response);
  }
}

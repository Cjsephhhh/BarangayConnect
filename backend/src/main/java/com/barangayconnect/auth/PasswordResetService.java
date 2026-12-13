package com.barangayconnect.auth;

import com.barangayconnect.audit.AuditLog;
import com.barangayconnect.audit.AuditLogRepository;
import com.barangayconnect.user.UserAccount;
import com.barangayconnect.user.UserRepository;
import jakarta.mail.MessagingException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.slf4j.LoggerFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PasswordResetService {
  private static final long TOKEN_LIFETIME_SECONDS = 900;
  private final UserRepository users;
  private final PasswordResetTokenRepository tokens;
  private final LoginSessionRepository sessions;
  private final AuditLogRepository audit;
  private final ObjectProvider<JavaMailSender> mailSenders;
  private final String frontendUrl;
  private final String fromAddress;
  private final String smtpHost;
  private final PasswordEncoder passwordEncoder;
  private final SecureRandom random = new SecureRandom();

  public PasswordResetService(
      UserRepository users,
      PasswordResetTokenRepository tokens,
      LoginSessionRepository sessions,
      AuditLogRepository audit,
      ObjectProvider<JavaMailSender> mailSenders,
      @Value("${app.frontend-url}") String frontendUrl,
      @Value("${SMTP_FROM:no-reply@barangayconnect.local}") String fromAddress,
      @Value("${SMTP_HOST:}") String smtpHost,
      PasswordEncoder passwordEncoder) {
    this.users = users;
    this.tokens = tokens;
    this.sessions = sessions;
    this.audit = audit;
    this.mailSenders = mailSenders;
    this.frontendUrl = frontendUrl;
    this.fromAddress = fromAddress;
    this.smtpHost = smtpHost;
    this.passwordEncoder = passwordEncoder;
  }

  @Transactional
  public void requestReset(String email, HttpServletRequest request) {
    JavaMailSender sender = mailSenders.getIfAvailable();
    if (smtpHost.isBlank() || sender == null) {
      LoggerFactory.getLogger(PasswordResetService.class).warn("Password recovery SMTP is not configured.");
      throw new ResponseStatusException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "Password recovery email is not configured. Contact the system administrator.");
    }

    String normalized = email.trim().toLowerCase(Locale.ROOT);
    UserAccount user = users.findByEmailIgnoreCase(normalized).orElse(null);
    if (user == null) return;

    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    String tokenHash = hash(rawToken);
    tokens.deleteByUser_IdAndUsedAtIsNull(user.getId());
    tokens.save(
        new PasswordResetToken(user, tokenHash, Instant.now().plusSeconds(TOKEN_LIFETIME_SECONDS)));

    String link = frontendUrl.replaceAll("/+$", "") + "/reset-password?token=" + rawToken;
    SimpleMailMessage message = new SimpleMailMessage();
    message.setFrom(fromAddress);
    message.setTo(user.getEmail());
    message.setSubject("BarangayConnect password reset");
    message.setText(
        "Hello "
            + user.getFullName()
            + ",\n\n"
            + "We received a request to reset your BarangayConnect password. "
            + "Use the secure link below within 15 minutes. This link can only be used once.\n\n"
            + link
            + "\n\nIf you did not request this change, you can ignore this email. "
            + "Your current password will remain unchanged.\n\nBarangayConnect");
    try {
      sender.send(message);
    } catch (MailException e) {
      logMailFailure(e);
      // Roll back the unused token and avoid disclosing account existence to the client.
      throw new DeliveryUnavailable();
    }
    audit.save(
        new AuditLog(
            user.getId(),
            user.getEmail(),
            "PASSWORD_RESET_REQUESTED",
            "USER_ACCOUNT",
            user.getId(),
            request.getRemoteAddr()));
  }

  // Keep diagnostics useful without logging recipients, credentials, message bodies or reset links.
  private static final Pattern SMTP_STATUS =
      Pattern.compile("(?m)^\\s*([245]\\d{2})(?:[ -]+([245]\\.\\d{1,3}\\.\\d{1,3}))?(?=[\\s-]|$)");

  private void logMailFailure(MailException failure) {
    var logger = LoggerFactory.getLogger(PasswordResetService.class);
    logger.warn("Password recovery email delivery failed: {}", failure.getClass().getSimpleName());
    var pending = new ArrayDeque<Throwable>();
    Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
    pending.add(failure);
    while (!pending.isEmpty() && visited.size() < 20) {
      Throwable cause = pending.removeFirst();
      if (!visited.add(cause)) continue;
      if (cause != failure) {
        String status = "unavailable";
        if (cause instanceof MessagingException && cause.getMessage() != null) {
          var match = SMTP_STATUS.matcher(cause.getMessage());
          if (match.find()) {
            status = match.group(1) + (match.group(2) == null ? "" : " " + match.group(2));
          }
        }
        logger.warn("SMTP diagnostic: cause={}, smtpStatus={}", cause.getClass().getSimpleName(), status);
      }
      if (cause.getCause() != null) pending.add(cause.getCause());
      if (cause instanceof MessagingException messaging && messaging.getNextException() != null) {
        pending.add(messaging.getNextException());
      }
      if (cause instanceof MailSendException send) {
        for (Exception nested : send.getMessageExceptions()) {
          if (nested != null) pending.add(nested);
        }
      }
    }
  }

  @Transactional
  public void resetPassword(String rawToken, String newPassword, String confirmPassword) {
    if (rawToken == null || rawToken.isBlank()) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "The reset link is invalid or expired.");
    }
    if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 72) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Password must be between 8 and 72 characters.");
    }
    if (!newPassword.equals(confirmPassword)) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "Password confirmation does not match.");
    }

    PasswordResetToken reset =
        tokens
            .findUnusedTokenForUpdate(hash(rawToken))
            .orElseThrow(
                () ->
                    new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "The reset link is invalid, expired, or already used."));
    if (!reset.getExpiresAt().isAfter(Instant.now())) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST,
          "The reset link has expired. Request a new password reset email.");
    }

    UserAccount user = reset.getUser();
    user.setPasswordHash(passwordEncoder.encode(newPassword));
    reset.markUsed();
    sessions.revokeAllForUser(user.getId());
    audit.save(
        new AuditLog(
            user.getId(),
            user.getEmail(),
            "PASSWORD_RESET_COMPLETED",
            "USER_ACCOUNT",
            user.getId(),
            null));
  }

  public static class DeliveryUnavailable extends ResponseStatusException {
    public DeliveryUnavailable() {
      super(HttpStatus.SERVICE_UNAVAILABLE, "Email delivery is temporarily unavailable.");
    }
  }

  private String hash(String value) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to process password reset token.", ex);
    }
  }
}

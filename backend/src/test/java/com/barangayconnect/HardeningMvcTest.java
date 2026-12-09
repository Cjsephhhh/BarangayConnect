package com.barangayconnect;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.barangayconnect.audit.AuditLogRepository;
import com.barangayconnect.auth.*;
import com.barangayconnect.cases.*;
import com.barangayconnect.config.SecurityConfig;
import com.barangayconnect.user.*;
import io.jsonwebtoken.Claims;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {CaseController.class, ProfileController.class}, properties = {
    "app.cors.allowed-origin=http://localhost:5173",
    "app.frontend-url=http://localhost:5173",
    "SMTP_HOST=localhost"
})
@Import({SecurityConfig.class, JwtAuthFilter.class, CaseService.class, PasswordResetService.class})
class HardeningMvcTest {
  @Autowired MockMvc mvc;
  @MockitoBean JwtService jwt;
  @MockitoBean LoginSessionRepository sessions;
  @MockitoBean UserRepository users;
  @MockitoBean JdbcTemplate db;
  @MockitoBean AuthService auth;
  @MockitoBean PasswordResetTokenRepository tokens;
  @MockitoBean AuditLogRepository audit;
  @MockitoBean JavaMailSender mail;

  private static final String EMAIL = "resident@example.test";
  private static final String TOKEN = "Bearer test-token";
  private static final String GUIDANCE = """
      {"sameCity":true,"urgent":false,"publicOfficial":false,"seriousOffense":false}
      """;
  private UserAccount resident;

  @BeforeEach
  void authenticatedResident() {
    resident = mock(UserAccount.class);
    when(resident.getId()).thenReturn(10L);
    when(resident.getEmail()).thenReturn(EMAIL);
    when(resident.getRole()).thenReturn(UserRole.RESIDENT);
    when(resident.isActive()).thenReturn(true);
    when(resident.getFullName()).thenReturn("Test Resident");
    when(resident.getAddress()).thenReturn("Test address");
    when(resident.getMobileNumber()).thenReturn("09000000001");
    when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(resident));
    Claims claims = mock(Claims.class);
    when(claims.getId()).thenReturn("test-session");
    when(jwt.parse("test-token")).thenReturn(claims);
    when(sessions.findByJti("test-session"))
        .thenReturn(Optional.of(new LoginSession(resident, "test-session", Instant.now().plusSeconds(600))));
  }

  @Test
  void validGuidanceReturns200() throws Exception {
    mvc.perform(post("/api/v1/cases/guidance").header("Authorization", TOKEN)
        .contentType(MediaType.APPLICATION_JSON).content(GUIDANCE))
        .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("May be suitable for barangay review"));
  }

  @Test
  void missingRequiredFieldsReturns400() throws Exception {
    mvc.perform(post("/api/v1/cases").header("Authorization", TOKEN)
        .contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isString());
    verifyNoInteractions(db);
  }

  @Test
  void malformedJsonReturns400() throws Exception {
    mvc.perform(post("/api/v1/cases/guidance").header("Authorization", TOKEN)
        .contentType(MediaType.APPLICATION_JSON).content("{"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").isString());
  }

  @Test
  void unauthenticatedRequestReturns401() throws Exception {
    mvc.perform(get("/api/v1/cases"))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").isString());
  }

  @Test
  void residentCannotUseOfficialEndpoint() throws Exception {
    mvc.perform(get("/api/v1/cases/officials").header("Authorization", TOKEN))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.message").isString());
  }

  @Test
  void otherResidentsCaseReturns404() throws Exception {
    when(db.queryForList("SELECT * FROM barangay_core.cases WHERE id = ?", 99L))
        .thenReturn(List.of(Map.of("id", 99L, "resident_id", 20L)));
    mvc.perform(get("/api/v1/cases/99").header("Authorization", TOKEN))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Case not found."));
  }

  @Test
  void missingCaseReturns404() throws Exception {
    when(db.queryForList("SELECT * FROM barangay_core.cases WHERE id = ?", 100L))
        .thenReturn(List.of());
    mvc.perform(get("/api/v1/cases/100").header("Authorization", TOKEN))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").isString());
  }

  @Test
  void expiredSessionReturns401() throws Exception {
    when(sessions.findByJti("test-session"))
        .thenReturn(Optional.of(new LoginSession(resident, "test-session", Instant.now().minusSeconds(1))));
    mvc.perform(get("/api/v1/cases").header("Authorization", TOKEN))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").isString());
  }

  @Test
  void unavailableSessionDatabaseReturns503WithoutDetails() throws Exception {
    when(sessions.findByJti("test-session")).thenThrow(new DataAccessResourceFailureException("internal connection details"));
    mvc.perform(get("/api/v1/cases").header("Authorization", TOKEN))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.message").value("The service is temporarily unavailable. Please retry shortly."));
  }

  @Test
  void smtpFailureReturnsSafeFallback() throws Exception {
    doThrow(new MailSendException("internal SMTP details")).when(mail).send(any(SimpleMailMessage.class));
    mvc.perform(post("/api/v1/profile/forgot-password").contentType(MediaType.APPLICATION_JSON)
        .content("{\"email\":\"resident@example.test\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("contact the administrator")));
    verify(mail).send(any(SimpleMailMessage.class));
    verifyNoInteractions(audit);
  }

  @Test
  void validComplaintReturns201() throws Exception {
    when(db.queryForObject(contains("INSERT INTO barangay_core.cases"), eq(Long.class), any(Object[].class)))
        .thenReturn(42L);
    when(db.queryForList("SELECT * FROM barangay_core.cases WHERE id = ?", 42L))
        .thenReturn(List.of(Map.of("id", 42L, "resident_id", 10L, "status", "SUBMITTED")));
    mvc.perform(post("/api/v1/cases").header("Authorization", TOKEN)
        .contentType(MediaType.APPLICATION_JSON)
        .content("""
          {"respondentName":"Test Respondent","respondentAddress":"Test address","respondentMobile":"09000000002",
           "category":"Neighborhood dispute","narrative":"A test complaint","incidentDate":"2025-01-01",
           "incidentPlace":"Test location","relationship":"Neighbor","language":"English","relief":"Mediation"}
          """))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(42))
        .andExpect(jsonPath("$.status").value("SUBMITTED"));
    verify(db).queryForObject(contains("INSERT INTO barangay_core.cases"), eq(Long.class), any(Object[].class));
  }
}

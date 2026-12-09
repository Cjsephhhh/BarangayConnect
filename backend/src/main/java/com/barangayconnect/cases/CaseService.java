package com.barangayconnect.cases;

import com.barangayconnect.user.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional
public class CaseService {
  private final JdbcTemplate db;
  private final UserRepository users;
  private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
  private static final Set<String> TERMINAL =
      Set.of("SETTLED", "UNSETTLED", "WITHDRAWN", "REFERRED");

  public CaseService(JdbcTemplate db, UserRepository users) {
    this.db = db;
    this.users = users;
  }

  private ResponseStatusException fail(HttpStatus status, String message) {
    return new ResponseStatusException(status, message);
  }

  private UserAccount actor(String email) {
    return users
        .findByEmailIgnoreCase(email)
        .filter(UserAccount::isActive)
        .orElseThrow(() -> fail(HttpStatus.FORBIDDEN, "Account not available."));
  }

  private boolean staff(UserAccount u) {
    return u.getRole() == UserRole.BARANGAY_SECRETARY || u.getRole() == UserRole.PUNONG_BARANGAY;
  }

  private Map<String, Object> one(String sql, Object... args) {
    var rows = db.queryForList(sql, args);
    if (rows.isEmpty()) throw fail(HttpStatus.NOT_FOUND, "Record not found.");
    return rows.get(0);
  }

  private Map<String, Object> access(UserAccount u, long id, boolean lock) {
    var row =
        one("SELECT * FROM barangay_core.cases WHERE id = ?" + (lock ? " FOR UPDATE" : ""), id);
    if (staff(u)) return row;
    if (u.getRole() == UserRole.RESIDENT && u.getId().equals(row.get("resident_id"))) return row;
    if (u.getRole() == UserRole.LUPON_MEMBER
        && Boolean.TRUE.equals(
            db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM barangay_core.hearings WHERE case_id=? AND official_id=? AND status <> 'CANCELLED')",
                Boolean.class,
                id,
                u.getId()))) return row;
    throw fail(HttpStatus.NOT_FOUND, "Case not found.");
  }

  private void require(boolean condition, String message) {
    if (!condition) throw fail(HttpStatus.BAD_REQUEST, message);
  }

  private String status(Map<String, Object> row) {
    return (String) row.get("status");
  }

  private void event(long id, String type, String description) {
    db.update(
        "INSERT INTO barangay_core.events(case_id,event_type,description) VALUES (?,?,?)",
        id,
        type,
        description);
  }

  private void transition(long id, String status, String remarks) {
    db.update("UPDATE barangay_core.cases SET status=? WHERE id=?", status, id);
    event(id, status, remarks);
  }

  public List<Map<String, Object>> accounts(String role) {
    return db.queryForList(
        "SELECT id, full_name FROM public.user_accounts WHERE role=? AND active=true ORDER BY full_name",
        role);
  }

  public List<Map<String, Object>> officials() {
    return db.queryForList(
        "SELECT id, full_name, role FROM public.user_accounts WHERE active=true AND role IN ('PUNONG_BARANGAY','LUPON_MEMBER') ORDER BY full_name");
  }

  public CaseController.CasePage list(
      String email, String status, String category, String search, LocalDate from, LocalDate to,
      int page, int size) {
    require(page >= 0 && page <= 100000 && size >= 1 && size <= 100, "Invalid pagination.");
    require(status.length() <= 32 && category.length() <= 80 && search.length() <= 220, "Search filters are too long.");
    require(from == null || to == null || !from.isAfter(to), "From date must not follow to date.");
    var u = actor(email);
    var sql =
        new StringBuilder(
            "SELECT id,case_number,complainant_name,respondent_name,category,status,created_at FROM barangay_core.cases c WHERE 1=1");
    var args = new ArrayList<Object>();
    if (u.getRole() == UserRole.RESIDENT) {
      sql.append(" AND resident_id=?");
      args.add(u.getId());
    } else if (u.getRole() == UserRole.LUPON_MEMBER) {
      sql.append(
          " AND EXISTS(SELECT 1 FROM barangay_core.hearings h WHERE h.case_id=c.id AND h.official_id=? AND h.status<>'CANCELLED')");
      args.add(u.getId());
    } else if (!staff(u)) {
      throw fail(HttpStatus.FORBIDDEN, "Access denied.");
    }
    if (!status.isBlank()) {
      sql.append(" AND status=?");
      args.add(status);
    }
    if (!category.isBlank()) {
      sql.append(" AND lower(category)=lower(?)");
      args.add(category);
    }
    if (!search.isBlank()) {
      sql.append(
          " AND (case_number ILIKE ? OR complainant_name ILIKE ? OR respondent_name ILIKE ?)");
      for (int i = 0; i < 3; i++) args.add("%" + search + "%");
    }
    if (from != null) {
      sql.append(" AND created_at>=?");
      args.add(java.sql.Timestamp.from(from.atStartOfDay(MANILA).toInstant()));
    }
    if (to != null) {
      sql.append(" AND created_at<?");
      args.add(java.sql.Timestamp.from(to.plusDays(1).atStartOfDay(MANILA).toInstant()));
    }
    sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
    args.add(size + 1);
    args.add((long) page * size);
    var rows = db.queryForList(sql.toString(), args.toArray());
    boolean hasNext = rows.size() > size;
    return new CaseController.CasePage(List.copyOf(rows.subList(0, Math.min(size, rows.size()))), page, size, hasNext);
  }

  public Map<String, Object> submit(String email, CaseController.Intake r) {
    var u = actor(email);
    UserAccount resident = u;
    if (u.getRole() == UserRole.BARANGAY_SECRETARY) {
      require(r.residentId() != null, "Select a registered resident.");
      resident =
          users
              .findById(r.residentId())
              .filter(x -> x.isActive() && x.getRole() == UserRole.RESIDENT)
              .orElseThrow(() -> fail(HttpStatus.BAD_REQUEST, "Resident not found."));
    } else if (u.getRole() != UserRole.RESIDENT) {
      throw fail(HttpStatus.FORBIDDEN, "Access denied.");
    }
    Long id =
        db.queryForObject(
            """
        INSERT INTO barangay_core.cases(resident_id,complainant_name,complainant_address,complainant_mobile,
          respondent_name,respondent_address,respondent_mobile,category,narrative,incident_date,incident_place,relationship,language,relief)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id
        """,
            Long.class,
            resident.getId(),
            resident.getFullName(),
            resident.getAddress(),
            resident.getMobileNumber(),
            r.respondentName().trim(),
            r.respondentAddress().trim(),
            r.respondentMobile(),
            r.category().trim(),
            r.narrative().trim(),
            r.incidentDate(),
            r.incidentPlace().trim(),
            r.relationship().trim(),
            r.language(),
            r.relief().trim());
    String number = String.format("BRGY-%d-%04d", LocalDate.now(MANILA).getYear(), id);
    db.update("UPDATE barangay_core.cases SET case_number=? WHERE id=?", number, id);
    event(id, "SUBMITTED", "Complaint submitted for official review.");
    return detail(email, id);
  }

  public Map<String, Object> detail(String email, long id) {
    var u = actor(email);
    var row = new LinkedHashMap<>(access(u, id, false));
    row.put(
        "timeline",
        db.queryForList(
            "SELECT id,event_type,description,created_at FROM barangay_core.events WHERE case_id=? ORDER BY id",
            id));
    row.put(
        "hearings",
        db.queryForList(
            "SELECT * FROM barangay_core.hearings WHERE case_id=? ORDER BY starts_at", id));
    row.put(
        "evidence",
        db.queryForList(
            "SELECT id,filename,mime_type,created_at FROM barangay_core.evidence WHERE case_id=? ORDER BY id",
            id));
    return row;
  }

  public Map<String, Object> correct(String email, long id, CaseController.Intake r) {
    var row = access(actor(email), id, true);
    require("RETURNED".equals(status(row)), "Only returned cases can be corrected.");
    db.update(
        """
        UPDATE barangay_core.cases SET respondent_name=?,respondent_address=?,respondent_mobile=?,category=?,
        narrative=?,incident_date=?,incident_place=?,relationship=?,language=?,relief=?,responsible_barangay=NULL WHERE id=?
        """,
        r.respondentName().trim(),
        r.respondentAddress().trim(),
        r.respondentMobile(),
        r.category().trim(),
        r.narrative().trim(),
        r.incidentDate(),
        r.incidentPlace().trim(),
        r.relationship().trim(),
        r.language(),
        r.relief().trim(),
        id);
    transition(id, "SUBMITTED", "Resident submitted corrections.");
    return detail(email, id);
  }

  public Map<String, Object> review(String email, long id, CaseController.Review r) {
    var row = access(actor(email), id, true);
    require(
        Set.of("SUBMITTED", "UNDER_REVIEW").contains(status(row)),
        "Only submitted or under-review cases can be reviewed.");
    String next = r.decision();
    require(
        Set.of("UNDER_REVIEW", "ACCEPTED", "RETURNED", "REFERRED").contains(next),
        "Invalid review decision.");
    if ("ACCEPTED".equals(next)) {
      require(
          r.barangay() != null && !r.barangay().isBlank(),
          "Enter the verified responsible barangay.");
      db.update(
          "UPDATE barangay_core.cases SET responsible_barangay=? WHERE id=?",
          r.barangay().trim(),
          id);
    }
    transition(id, next, r.remarks().trim());
    return detail(email, id);
  }

  private Map<String, Object> hearing(long id, long hearingId) {
    return one(
        "SELECT * FROM barangay_core.hearings WHERE case_id=? AND id=? FOR UPDATE", id, hearingId);
  }

  private UserAccount validateHearing(long id, Long excluded, CaseController.Hearing r) {
    require(
        r.startsAt().isAfter(Instant.now()) && r.endsAt().isAfter(r.startsAt()),
        "Enter a future hearing with an end after its start.");
    require(
        Duration.between(r.startsAt(), r.endsAt()).compareTo(Duration.ofHours(8)) <= 0,
        "Hearing duration cannot exceed eight hours.");
    var official =
        users
            .findById(r.officialId())
            .filter(UserAccount::isActive)
            .orElseThrow(() -> fail(HttpStatus.BAD_REQUEST, "Presiding official not found."));
    require(
        ("MEDIATION".equals(r.type()) && official.getRole() == UserRole.PUNONG_BARANGAY)
            || ("CONCILIATION".equals(r.type()) && official.getRole() == UserRole.LUPON_MEMBER),
        "Choose a presiding official matching the hearing type.");
    // Serialize scheduling writes so concurrent requests cannot book the same venue or official.
    db.execute("LOCK TABLE barangay_core.hearings IN SHARE ROW EXCLUSIVE MODE");
    var overlap =
        db.queryForObject(
            """
        SELECT EXISTS(SELECT 1 FROM barangay_core.hearings
          WHERE status='SCHEDULED' AND id<>? AND starts_at<? AND ends_at>?
          AND (case_id=? OR official_id=? OR lower(venue)=lower(?)))
        """,
            Boolean.class,
            excluded == null ? -1L : excluded,
            java.sql.Timestamp.from(r.endsAt()),
            java.sql.Timestamp.from(r.startsAt()),
            id,
            official.getId(),
            r.venue().trim());
    if (Boolean.TRUE.equals(overlap)) {
      throw fail(HttpStatus.CONFLICT, "The case, venue or official already has an overlapping hearing.");
    }
    return official;
  }

  public Map<String, Object> schedule(String email, long id, CaseController.Hearing r) {
    var row = access(actor(email), id, true);
    String current = status(row);
    if ("MEDIATION".equals(r.type())) {
      require(
          Set.of("ACCEPTED", "FOR_MEDIATION").contains(current),
          "Accept the complaint before scheduling mediation.");
    } else {
      require(
          Set.of("FOR_MEDIATION", "FOR_CONCILIATION").contains(current),
          "Mediation must precede conciliation.");
      require(
          Boolean.TRUE.equals(
              db.queryForObject(
                  "SELECT EXISTS(SELECT 1 FROM barangay_core.hearings WHERE case_id=? AND hearing_type='MEDIATION' AND status='COMPLETED')",
                  Boolean.class,
                  id)),
          "Record mediation attendance before conciliation.");
    }
    var official = validateHearing(id, null, r);
    db.update(
        """
        INSERT INTO barangay_core.hearings(case_id,official_id,official_name,hearing_type,starts_at,ends_at,venue)
        VALUES(?,?,?,?,?,?,?)
        """,
        id,
        official.getId(),
        official.getFullName(),
        r.type(),
        java.sql.Timestamp.from(r.startsAt()),
        java.sql.Timestamp.from(r.endsAt()),
        r.venue().trim());
    transition(
        id,
        "FOR_" + r.type(),
        "Hearing scheduled: " + r.startsAt().atZone(MANILA) + " at " + r.venue().trim());
    return detail(email, id);
  }

  public Map<String, Object> attendance(
      String email, long id, long hearingId, CaseController.Attendance r) {
    var u = actor(email);
    var row = access(u, id, true);
    require(!TERMINAL.contains(status(row)), "Case is closed.");
    var h = hearing(id, hearingId);
    require("SCHEDULED".equals(h.get("status")), "Hearing is not scheduled.");
    if (!staff(u) && !u.getId().equals(h.get("official_id")))
      throw fail(HttpStatus.FORBIDDEN, "Not assigned to this hearing.");
    require(
        !Boolean.TRUE.equals(
            db.queryForObject(
                "SELECT starts_at>now() FROM barangay_core.hearings WHERE id=?",
                Boolean.class,
                hearingId)),
        "Attendance cannot be recorded before the hearing.");
    db.update(
        "UPDATE barangay_core.hearings SET complainant_present=?,respondent_present=?,status='COMPLETED' WHERE id=?",
        r.complainantPresent(),
        r.respondentPresent(),
        hearingId);
    event(id, "ATTENDANCE", "Hearing attendance recorded.");
    return detail(email, id);
  }

  public Map<String, Object> cancel(String email, long id, long hearingId, String reason) {
    var row = access(actor(email), id, true);
    require(!TERMINAL.contains(status(row)), "Case is closed.");
    var h = hearing(id, hearingId);
    require("SCHEDULED".equals(h.get("status")), "Only scheduled hearings can be cancelled.");
    db.update(
        "UPDATE barangay_core.hearings SET status='CANCELLED',reason=? WHERE id=?",
        reason.trim(),
        hearingId);
    event(id, "HEARING_CANCELLED", reason.trim());
    return detail(email, id);
  }

  public Map<String, Object> reschedule(
      String email, long id, long hearingId, CaseController.Reschedule request) {
    var row = access(actor(email), id, true);
    require(!TERMINAL.contains(status(row)), "Case is closed.");
    var h = hearing(id, hearingId);
    require("SCHEDULED".equals(h.get("status")), "Only scheduled hearings can be rescheduled.");
    var r = request.hearing();
    require(
        r.type().equals(h.get("hearing_type")),
        "Hearing type cannot be changed during rescheduling.");
    var official = validateHearing(id, hearingId, r);
    db.update(
        "UPDATE barangay_core.hearings SET official_id=?,official_name=?,starts_at=?,ends_at=?,venue=?,reason=? WHERE id=?",
        official.getId(),
        official.getFullName(),
        java.sql.Timestamp.from(r.startsAt()),
        java.sql.Timestamp.from(r.endsAt()),
        r.venue().trim(),
        request.reason().trim(),
        hearingId);
    event(
        id,
        "HEARING_RESCHEDULED",
        request.reason().trim() + "; new schedule: " + r.startsAt().atZone(MANILA));
    return detail(email, id);
  }

  public Map<String, Object> outcome(String email, long id, CaseController.Outcome r) {
    var row = access(actor(email), id, true);
    require(
        Set.of("FOR_MEDIATION", "FOR_CONCILIATION").contains(status(row)),
        "A hearing must precede an outcome.");
    String type = "UNSETTLED".equals(r.status()) ? "CONCILIATION" : status(row).substring(4);
    require(
        Boolean.TRUE.equals(
            db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM barangay_core.hearings WHERE case_id=? AND hearing_type=? AND status='COMPLETED')",
                Boolean.class,
                id,
                type)),
        "Complete the required hearing before recording the outcome.");
    require(
        !Boolean.TRUE.equals(
            db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM barangay_core.hearings WHERE case_id=? AND status='SCHEDULED')",
                Boolean.class,
                id)),
        "Complete or cancel outstanding hearings first.");
    db.update(
        "UPDATE barangay_core.cases SET outcome_type=?,outcome_terms=?,outcome_date=? WHERE id=?",
        r.type(),
        r.terms().trim(),
        r.date(),
        id);
    transition(id, r.status(), "Official recorded the case outcome.");
    return detail(email, id);
  }

  public Map<String, Object> withdraw(String email, long id, String reason) {
    var row = access(actor(email), id, true);
    require(
        Set.of("SUBMITTED", "UNDER_REVIEW", "RETURNED", "ACCEPTED").contains(status(row)),
        "Withdrawal is only available before a hearing is scheduled.");
    transition(id, "WITHDRAWN", reason.trim());
    return detail(email, id);
  }

  public Map<String, Object> upload(String email, long id, MultipartFile file)
      throws java.io.IOException {
    var row = access(actor(email), id, true);
    require(
        Set.of("SUBMITTED", "UNDER_REVIEW", "RETURNED", "ACCEPTED").contains(status(row)),
        "Evidence submission is closed for this case.");
    require(
        file.getSize() > 0 && file.getSize() <= 5L * 1024 * 1024,
        "Evidence must be between 1 byte and 5 MB.");
    require(
        db.queryForObject(
                "SELECT count(*) FROM barangay_core.evidence WHERE case_id=?", Long.class, id)
            < 5,
        "Maximum five evidence files per case.");
    byte[] data = file.getBytes();
    String name =
        Optional.ofNullable(file.getOriginalFilename())
            .orElse("")
            .replaceAll("[^a-zA-Z0-9._-]", "_");
    require(!name.isBlank() && name.length() <= 200, "Invalid filename.");
    String lower = name.toLowerCase(Locale.ROOT);
    String mime = null;
    if ((lower.endsWith(".jpg") || lower.endsWith(".jpeg"))
        && data.length >= 3
        && (data[0] & 255) == 255
        && (data[1] & 255) == 216
        && (data[2] & 255) == 255) mime = "image/jpeg";
    if (lower.endsWith(".png")
        && data.length >= 8
        && Arrays.equals(
            Arrays.copyOf(data, 8), new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10}))
      mime = "image/png";
    if (lower.endsWith(".pdf")
        && data.length >= 5
        && new String(data, 0, 5, java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-"))
      mime = "application/pdf";
    require(mime != null, "Only valid JPG, PNG and PDF evidence is allowed.");
    db.update(
        "INSERT INTO barangay_core.evidence(case_id,filename,mime_type,contents) VALUES(?,?,?,?)",
        id,
        name,
        mime,
        data);
    event(id, "EVIDENCE_ADDED", "Evidence attachment added.");
    return detail(email, id);
  }

  public Map<String, Object> download(String email, long id, long evidenceId) {
    access(actor(email), id, false);
    return one(
        "SELECT filename,contents FROM barangay_core.evidence WHERE case_id=? AND id=?",
        id,
        evidenceId);
  }
}

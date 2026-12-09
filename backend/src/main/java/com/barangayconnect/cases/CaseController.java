package com.barangayconnect.cases;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/cases")
@PreAuthorize("hasAnyRole('RESIDENT','BARANGAY_SECRETARY','PUNONG_BARANGAY','LUPON_MEMBER')")
public class CaseController {
  private final CaseService service;

  public CaseController(CaseService service) {
    this.service = service;
  }

  public record Intake(
      @NotBlank @Size(max = 120) String respondentName,
      @NotBlank @Size(max = 220) String respondentAddress,
      @NotBlank @Pattern(regexp = "09[0-9]{9}") String respondentMobile,
      @NotBlank @Size(max = 80) String category,
      @NotBlank @Size(max = 8000) String narrative,
      @NotNull @PastOrPresent LocalDate incidentDate,
      @NotBlank @Size(max = 220) String incidentPlace,
      @NotBlank @Size(max = 120) String relationship,
      @NotBlank @Pattern(regexp = "English|Filipino|Cebuano") String language,
      @NotBlank @Size(max = 4000) String relief,
      Long residentId) {}

  public record Review(
      @NotBlank String decision,
      @NotBlank @Size(max = 2000) String remarks,
      @Size(max = 160) String barangay) {}

  public record Hearing(
      @NotNull Long officialId,
      @NotBlank @Pattern(regexp = "MEDIATION|CONCILIATION") String type,
      @NotNull Instant startsAt,
      @NotNull Instant endsAt,
      @NotBlank @Size(max = 160) String venue) {}

  public record Attendance(
      @NotNull Boolean complainantPresent, @NotNull Boolean respondentPresent) {}

  public record Reason(@NotBlank @Size(max = 2000) String reason) {}

  public record Reschedule(
      @Valid @NotNull Hearing hearing, @NotBlank @Size(max = 2000) String reason) {}

  public record Outcome(
      @NotBlank @Pattern(regexp = "SETTLED|UNSETTLED") String status,
      @NotBlank @Size(max = 40) String type,
      @NotBlank @Size(max = 8000) String terms,
      @NotNull @PastOrPresent LocalDate date) {}

  public record Guidance(
      @NotNull Boolean sameCity,
      @NotNull Boolean urgent,
      @NotNull Boolean publicOfficial,
      @NotNull Boolean seriousOffense) {}

  @PostMapping("/guidance")
  public Map<String, Object> guidance(@Valid @RequestBody Guidance request) {
    boolean review =
        !request.sameCity()
            || request.urgent()
            || request.publicOfficial()
            || request.seriousOffense();
    return Map.of(
        "result",
        review ? "Needs official review or referral" : "May be suitable for barangay review",
        "steps",
        List.of(
            "File complaint",
            "Official review",
            "Mediation",
            "Conciliation if appropriate",
            "Record outcome"),
        "documents",
        List.of("Valid identification", "Party names and addresses", "Relevant evidence"),
        "notice",
        "Informational guidance only, not legal advice. Barangay officials determine eligibility and venue. Seek immediate emergency assistance if you are in danger.");
  }

  @GetMapping
  public CasePage list(
      Authentication auth,
      @RequestParam(defaultValue = "") String status,
      @RequestParam(defaultValue = "") String category,
      @RequestParam(defaultValue = "") String search,
      @RequestParam(required = false) LocalDate from,
      @RequestParam(required = false) LocalDate to,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "25") int size) {
    return service.list(auth.getName(), status, category, search, from, to, page, size);
  }

  public record CasePage(List<Map<String, Object>> items, int page, int size, boolean hasNext) {}

  @GetMapping("/residents")
  @PreAuthorize("hasRole('BARANGAY_SECRETARY')")
  public List<Map<String, Object>> residents() {
    return service.accounts("RESIDENT");
  }

  @GetMapping("/officials")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY')")
  public List<Map<String, Object>> officials() {
    return service.officials();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasAnyRole('RESIDENT','BARANGAY_SECRETARY')")
  public Map<String, Object> submit(Authentication auth, @Valid @RequestBody Intake request) {
    return service.submit(auth.getName(), request);
  }

  @GetMapping("/{id}")
  public Map<String, Object> detail(Authentication auth, @PathVariable long id) {
    return service.detail(auth.getName(), id);
  }

  @PutMapping("/{id}/correction")
  @PreAuthorize("hasRole('RESIDENT')")
  public Map<String, Object> correct(
      Authentication auth, @PathVariable long id, @Valid @RequestBody Intake request) {
    return service.correct(auth.getName(), id, request);
  }

  @PatchMapping("/{id}/review")
  @PreAuthorize("hasRole('BARANGAY_SECRETARY')")
  public Map<String, Object> review(
      Authentication auth, @PathVariable long id, @Valid @RequestBody Review request) {
    return service.review(auth.getName(), id, request);
  }

  @PostMapping("/{id}/hearings")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY')")
  public Map<String, Object> schedule(
      Authentication auth, @PathVariable long id, @Valid @RequestBody Hearing request) {
    return service.schedule(auth.getName(), id, request);
  }

  @PatchMapping("/{id}/hearings/{hearingId}/attendance")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY','LUPON_MEMBER')")
  public Map<String, Object> attendance(
      Authentication auth,
      @PathVariable long id,
      @PathVariable long hearingId,
      @Valid @RequestBody Attendance request) {
    return service.attendance(auth.getName(), id, hearingId, request);
  }

  @PatchMapping("/{id}/hearings/{hearingId}/cancel")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY')")
  public Map<String, Object> cancel(
      Authentication auth,
      @PathVariable long id,
      @PathVariable long hearingId,
      @Valid @RequestBody Reason request) {
    return service.cancel(auth.getName(), id, hearingId, request.reason());
  }

  @PatchMapping("/{id}/hearings/{hearingId}/reschedule")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY')")
  public Map<String, Object> reschedule(
      Authentication auth,
      @PathVariable long id,
      @PathVariable long hearingId,
      @Valid @RequestBody Reschedule request) {
    return service.reschedule(auth.getName(), id, hearingId, request);
  }

  @PatchMapping("/{id}/outcome")
  @PreAuthorize("hasAnyRole('BARANGAY_SECRETARY','PUNONG_BARANGAY')")
  public Map<String, Object> outcome(
      Authentication auth, @PathVariable long id, @Valid @RequestBody Outcome request) {
    return service.outcome(auth.getName(), id, request);
  }

  @PatchMapping("/{id}/withdraw")
  @PreAuthorize("hasRole('RESIDENT')")
  public Map<String, Object> withdraw(
      Authentication auth, @PathVariable long id, @Valid @RequestBody Reason request) {
    return service.withdraw(auth.getName(), id, request.reason());
  }

  @PostMapping(value = "/{id}/evidence", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @PreAuthorize("hasAnyRole('RESIDENT','BARANGAY_SECRETARY')")
  public Map<String, Object> upload(
      Authentication auth, @PathVariable long id, @RequestParam("file") MultipartFile file)
      throws java.io.IOException {
    return service.upload(auth.getName(), id, file);
  }

  @GetMapping("/{id}/evidence/{evidenceId}")
  public ResponseEntity<byte[]> download(
      Authentication auth, @PathVariable long id, @PathVariable long evidenceId) {
    var file = service.download(auth.getName(), id, evidenceId);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename((String) file.get("filename"), java.nio.charset.StandardCharsets.UTF_8)
                .build()
                .toString())
        .header("X-Content-Type-Options", "nosniff")
        .body((byte[]) file.get("contents"));
  }
}

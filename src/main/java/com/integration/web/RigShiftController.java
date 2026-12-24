package com.integration.web;

import com.integration.domain.RigShift;
import com.integration.repository.RigShiftRepository;
import com.integration.security.CurrentUserService;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * rig 실행 기록(요약)을 여러 PC가 함께 보는 곳. 실행은 PC에서만 하고, 여기서는 저장·조회·삭제만 합니다.
 *
 *  - PUT    /api/rig/shifts          기록 하나 저장(같은 PC·실행 id면 덮어씀, 여러 번 보내도 한 줄)
 *  - GET    /api/rig/shifts?limit=   최신순 목록
 *  - DELETE /api/rig/shifts/{id}     하나 지우기
 *
 * 기기 토큰을 scope=rig 로 만들면 이 경로만 쓸 수 있습니다(JwtAuthenticationFilter).
 */
@RestController
@RequestMapping("/api/rig/shifts")
public class RigShiftController {

    static final int MAX_LIMIT = 500;
    private static final int MAX_PRS = 10;
    private static final Pattern SHIFT_ID = Pattern.compile("\\d{8}-\\d{6}(-\\d{1,3})?");
    /** 화면에서 링크로 쓰므로 GitHub PR 주소만 받음(javascript: 등 차단). */
    private static final Pattern PR_URL =
            Pattern.compile("https://github\\.com/[A-Za-z0-9._-]{1,100}/[A-Za-z0-9._-]{1,100}/pull/\\d{1,10}");
    private static final Set<String> STATUSES = Set.of("ok", "stopped", "incomplete", "error");

    public record ShiftRequest(String machine, String shiftId, String rig, String title, String task, String status,
                               Double costUsd, List<String> prUrls, Instant startedAt) {}

    public record ShiftView(Long id, String machine, String shiftId, String rig, String title, String task,
                            String status, Double costUsd, List<String> prUrls, Instant startedAt, Instant updatedAt) {
        static ShiftView of(RigShift s) {
            return new ShiftView(s.getId(), s.getMachine(), s.getShiftId(), s.getRig(), s.getTitle(), s.getTask(),
                    s.getStatus(), s.getCostUsd(), s.getPrUrls().lines().toList(), s.getStartedAt(), s.getUpdatedAt());
        }
    }

    private final RigShiftRepository repo;
    private final CurrentUserService currentUser;

    public RigShiftController(RigShiftRepository repo, CurrentUserService currentUser) {
        this.repo = repo;
        this.currentUser = currentUser;
    }

    @PutMapping
    public ShiftView save(@RequestBody ShiftRequest req) {
        Long userId = currentUser.requireId();
        String machine = required(req.machine(), "machine", 60);
        if (req.shiftId() == null || !SHIFT_ID.matcher(req.shiftId()).matches()) throw bad("shiftId 형식이 맞지 않아요.");
        if (req.status() == null || !STATUSES.contains(req.status())) throw bad("status 값이 맞지 않아요.");
        if (req.startedAt() == null) throw bad("startedAt 이 필요해요.");
        Double cost = req.costUsd();
        if (cost != null && (!Double.isFinite(cost) || cost < 0)) throw bad("costUsd 값이 맞지 않아요.");

        RigShift s = repo.findByUserIdAndMachineAndShiftId(userId, machine, req.shiftId()).orElseGet(RigShift::new);
        s.setUserId(userId);
        s.setMachine(machine);
        s.setShiftId(req.shiftId());
        s.setRig(required(req.rig(), "rig", 100));
        s.setTitle(cut(req.title(), 200));
        s.setTask(required(req.task(), "task", 500));
        s.setStatus(req.status());
        s.setCostUsd(cost);
        s.setPrUrls(joinPrUrls(req.prUrls()));
        s.setStartedAt(req.startedAt());
        s.setUpdatedAt(Instant.now());
        return ShiftView.of(repo.save(s));
    }

    @GetMapping
    public List<ShiftView> list(@RequestParam(defaultValue = "100") int limit) {
        int n = Math.max(1, Math.min(limit, MAX_LIMIT));
        return repo.findByUserIdOrderByStartedAtDescIdDesc(currentUser.requireId(), Limit.of(n))
                .stream().map(ShiftView::of).toList();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        repo.delete(repo.findByIdAndUserId(id, currentUser.requireId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "그 기록을 찾을 수 없어요.")));
    }

    static String joinPrUrls(List<String> urls) {
        if (urls == null) return "";
        if (urls.size() > MAX_PRS) throw bad("PR은 " + MAX_PRS + "개까지예요.");
        for (String u : urls) {
            if (u == null || !PR_URL.matcher(u).matches()) throw bad("GitHub PR 주소만 받을 수 있어요.");
        }
        return String.join("\n", urls);
    }

    private static String required(String value, String name, int max) {
        String v = cut(value, max);
        if (v == null) throw bad(name + " 이(가) 필요해요.");
        return v;
    }

    /** 앞뒤 공백을 떼고 길이를 맞춤. 비었으면 null. */
    private static String cut(String value, int max) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty()) return null;
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

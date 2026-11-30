package com.integration.web;

import com.integration.ai.AiJobService;
import com.integration.ai.AiService;
import com.integration.ai.ConversationService;
import com.integration.ai.ProjectStore;
import com.integration.ai.SttService;
import com.integration.domain.User;
import com.integration.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * G2 안경 "Claude에게 묻기". 로그인 + 허용 계정(AI_ALLOWED_EMAILS)만 쓸 수 있습니다.
 *
 *  - POST /api/ai/ask           : 바로 답(짧은 질문용, 100초 넘으면 Cloudflare가 끊음)
 *  - POST /api/ai/jobs          : 백그라운드로 시작 → GET /api/ai/jobs/{id} 로 진행 상황·답 확인
 *  - GET  /api/ai/jobs/latest   : 어느 화면에서 물었든 가장 최근 질문 (안경 앱이 따라감)
 *  - POST /api/ai/conversation/reset : 안경의 최근 질문 표시 비우기
 *  - /api/ai/conversations       : 프로젝트별 여러 대화(목록·새 대화·내역·이름 바꾸기·삭제), DB에 저장
 *  - /api/ai/projects           : Claude가 읽을 프로젝트(GitHub 클론, zip 업로드) 관리
 *  - POST /api/ai/transcribe    : 안경 마이크 음성(PCM) → 텍스트 (서버의 whisper)
 */
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private static final int MAX_QUESTION_CHARS = 4000;
    private static final String PHOTO_DEFAULT_QUESTION =
            "사진 속 요구사항과 코드를 보고, 요구사항대로 동작하려면 어디를 어떻게 수정해야 하는지 알려줘.";

    private final AiService ai;
    private final AiJobService jobs;
    private final ProjectStore projects;
    private final SttService stt;
    private final com.integration.ai.CloudSttService cloud;
    private final ConversationService conversations;
    private final CurrentUserService currentUser;

    // ---------- 안경에 띄우기 ----------
    // 폰·PC에서 보고 있는 대화의 답 하나를 안경에 띄웁니다(켤 때만). 서버 메모리에만 두며, 재시작하면 꺼집니다.
    public record GlassesPin(Long conversationId, Long turnId, java.time.Instant at) {}
    public record GlassesPinRequest(Long conversationId, Long turnId) {}
    private final java.util.Map<Long, GlassesPin> glassesPins = new java.util.concurrent.ConcurrentHashMap<>();

    private final com.integration.ai.UserApiKeyService userKeys;

    public AiController(AiService ai, AiJobService jobs, ProjectStore projects, SttService stt,
                        ConversationService conversations, CurrentUserService currentUser,
                        com.integration.ai.UserApiKeyService userKeys, com.integration.ai.CloudSttService cloud) {
        this.userKeys = userKeys;
        this.cloud = cloud;
        this.ai = ai;
        this.jobs = jobs;
        this.projects = projects;
        this.stt = stt;
        this.conversations = conversations;
        this.currentUser = currentUser;
    }

    /**
     * voice: 서버에 음성 인식(whisper)이 설치돼 있어 마이크로 물을 수 있는지.
     * engine: 구독(Claude Code) 상태와 API 키 유무 — 화면에 "구독으로 답하는 중 / 한도라 API" 표시용.
     */
    /** owner: 서버 주인(서버 키·구독·프로젝트). key: 내 API 키 등록 상태(다른 사용자용). */
    public record StatusResponse(boolean enabled, boolean voice, AiService.EngineState engine, boolean owner,
                                 com.integration.ai.UserApiKeyService.Info key) {}
    public record TranscribeResponse(String text) {}

    /** 앱이 "Claude에게 묻기" 메뉴를 보여줄지 정합니다. 허용된 계정이 아니면 메뉴 자체가 숨겨집니다. */
    @GetMapping("/status")
    public StatusResponse status() {
        User u = currentUser.require();
        boolean enabled = ai.isEnabledFor(u.getEmail());
        boolean owner = ai.isOwner(u.getEmail());
        return new StatusResponse(enabled, enabled && stt.isAvailable(), owner ? ai.engineState() : null, owner, userKeys.info(u.getId()));
    }

    // ---------- 내 API 키 (다른 사용자가 자기 비용으로 쓰기) ----------
    public record KeyRequest(String key) {}

    @GetMapping("/key")
    public com.integration.ai.UserApiKeyService.Info myKey() {
        return userKeys.info(currentUser.require().getId());
    }

    @PutMapping("/key")
    public com.integration.ai.UserApiKeyService.Info saveKey(@RequestBody KeyRequest req) {
        return userKeys.save(currentUser.require().getId(), req.key());
    }

    @DeleteMapping("/key")
    public void deleteKey() {
        userKeys.delete(currentUser.require().getId());
    }

    /** audio: PCM 16bit little-endian 모노. rate: 샘플레이트(기본 16000). */
    @PostMapping("/transcribe")
    public TranscribeResponse transcribe(@RequestParam("audio") MultipartFile audio,
                                         @RequestParam(value = "rate", defaultValue = "16000") int rate) throws java.io.IOException {
        User u = requireAllowed();
        byte[] pcm = audio.getBytes();
        long t0 = System.currentTimeMillis();
        // 주인은 클라우드(1초 안팎). 파이 whisper는 질문 하나에 수십 초가 걸려 '받아 적는 중'에 오래 머물러요.
        boolean useCloud = cloud.isAvailable() && ai.isOwner(u.getEmail());
        String text = useCloud ? cloud.transcribe(pcm, rate, "ko") : stt.transcribe(pcm, rate);
        org.slf4j.LoggerFactory.getLogger(AiController.class).info("음성 질문 {}초 [{} {}ms] → \"{}\"",
                String.format("%.1f", pcm.length / 2.0 / rate), useCloud ? "deepgram" : "whisper",
                System.currentTimeMillis() - t0, text.length() > 60 ? text.substring(0, 60) : text);
        return new TranscribeResponse(text);
    }

    /**
     * conversationId: 이어 갈 대화. 없으면 project로 새 대화를 만듭니다(대화의 프로젝트가 우선).
     * project: 읽게 할 프로젝트 이름(없으면 일반 질문).
     * history: 예전 앱(0.1.5)만 보냅니다. 있으면 저장하지 않고 그 기록을 씁니다.
     */
    public record AskRequest(String question, List<AiService.Turn> history, List<AiService.Image> images,
                             String project, Long conversationId) {}
    /** answer: 안경용 요약, detail: 폰용 전체 답(코드 등, 없으면 null), steps: 할 일로 저장할 작업 단계. */
    public record AskResponse(String answer, String detail, List<String> steps) {}
    public record JobStarted(String jobId, Long conversationId) {}

    @PostMapping("/ask")
    public AskResponse ask(@RequestBody AskRequest req) {
        User user = requireAllowed();
        String q = question(req);
        AiService.Answer a = ai.ask(user.getId(), user.getEmail(), q, req.history(), req.images(), projectRef(req.project()), p -> {});
        return new AskResponse(a.summary(), a.detail(), a.steps());
    }

    @PostMapping("/jobs")
    public JobStarted startJob(@RequestBody AskRequest req) {
        User user = requireAllowed();
        String q = question(req);
        Long id = user.getId();
        String email = user.getEmail();
        boolean legacy = req.history() != null;
        Long conversationId = null;
        String projectName = req.project();
        if (!legacy) {
            ConversationService.ConversationView conv = req.conversationId() != null
                    ? conversations.get(id, req.conversationId())
                    : conversations.create(id, req.project());
            conversationId = conv.id();
            projectName = conv.project();
        }
        // 프로젝트 확인은 여기서(요청 스레드) 해서, 없는 프로젝트면 바로 에러로 알립니다.
        AiService.ProjectRef project = projectRef(projectName);
        int imageCount = req.images() == null ? 0 : req.images().size();
        String jobId = jobs.start(id, conversationId, q, projectName, imageCount, req.history(), (history, progress) ->
                ai.ask(id, email, q, history, req.images(), project, progress));
        return new JobStarted(jobId, conversationId);
    }

    /** 가장 최근 질문. 없으면 빈 응답(null). */
    @GetMapping("/jobs/latest")
    public AiJobService.JobView latestJob() {
        return jobs.latest(currentUser.require().getId());
    }

    @PostMapping("/conversation/reset")
    public void resetConversation() {
        jobs.reset(currentUser.require().getId());
    }

    @GetMapping("/jobs/{id}")
    public AiJobService.JobView job(@PathVariable String id) {
        return jobs.get(currentUser.require().getId(), id);
    }

    // ---------- 대화 ----------

    public record CreateConversationRequest(String project) {}
    public record RenameConversationRequest(String title) {}

    @GetMapping("/conversations")
    public List<ConversationService.ConversationView> listConversations() {
        return conversations.list(currentUser.require().getId());
    }

    @PostMapping("/conversations")
    public ConversationService.ConversationView createConversation(@RequestBody CreateConversationRequest req) {
        return conversations.create(currentUser.require().getId(), req.project());
    }

    /** PC Claude Code 세션 가져오기(동기화 스크립트용). 같은 externalId면 새로 생긴 질문만 붙습니다. */
    public record ImportConversationRequest(String externalId, String title, List<ConversationService.ImportedTurn> turns) {}

    @PostMapping("/conversations/import")
    public ConversationService.ImportResult importConversation(@RequestBody ImportConversationRequest req) {
        if (req.turns() != null && req.turns().size() > 2000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "한 번에 2000개까지 보낼 수 있어요.");
        return conversations.importTurns(currentUser.require().getId(), req.externalId(), req.title(), req.turns());
    }

    // 안경 앱(Even 앱)이 켜져 있는지: 앱이 몇 초마다 신호를 보내고, 웹은 이걸 보고 오른쪽 안경 화면을 켜고 끕니다.
    private final java.util.Map<Long, java.time.Instant> glassesSeen = new java.util.concurrent.ConcurrentHashMap<>();
    public record GlassesOnline(boolean online, java.time.Instant lastSeen) {}

    @PutMapping("/glasses/heartbeat")
    public void glassesHeartbeat() {
        glassesSeen.put(currentUser.require().getId(), java.time.Instant.now());
    }

    @GetMapping("/glasses/online")
    public GlassesOnline glassesOnline() {
        java.time.Instant t = glassesSeen.get(currentUser.require().getId());
        return new GlassesOnline(t != null && t.isAfter(java.time.Instant.now().minusSeconds(30)), t);
    }

    /** 지금 안경에 띄운 답. 없으면 빈 응답(null). */
    @GetMapping("/glasses")
    public GlassesPin glassesPin() {
        return glassesPins.get(currentUser.require().getId());
    }

    @PutMapping("/glasses")
    public GlassesPin pinToGlasses(@RequestBody GlassesPinRequest req) {
        Long uid = currentUser.require().getId();
        if (req.conversationId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "conversationId가 필요합니다.");
        conversations.get(uid, req.conversationId()); // 내 대화인지 확인(아니면 404)
        GlassesPin p = new GlassesPin(req.conversationId(), req.turnId(), java.time.Instant.now());
        glassesPins.put(uid, p);
        return p;
    }

    @DeleteMapping("/glasses")
    public void unpinGlasses() {
        glassesPins.remove(currentUser.require().getId());
    }

    @GetMapping("/conversations/{id}")
    public ConversationService.Detail conversation(@PathVariable Long id) {
        return conversations.detail(currentUser.require().getId(), id);
    }

    @PatchMapping("/conversations/{id}")
    public ConversationService.ConversationView renameConversation(@PathVariable Long id, @RequestBody RenameConversationRequest req) {
        return conversations.rename(currentUser.require().getId(), id, req.title());
    }

    @DeleteMapping("/conversations/{id}")
    public void deleteConversation(@PathVariable Long id) {
        conversations.delete(currentUser.require().getId(), id);
    }

    // ---------- 프로젝트 ----------

    public record AddGitRequest(String url, String name) {}

    @GetMapping("/projects")
    public List<ProjectStore.Project> listProjects() {
        // 프로젝트(서버에 받은 저장소)는 서버 주인만 — 다른 사용자에겐 빈 목록
        return ai.isOwner(requireAllowed().getEmail()) ? projects.list() : List.of();
    }

    /** privateRepos: 서버에 GitHub 토큰이 있어 비공개 저장소도 받을 수 있는지. */
    public record ProjectSettings(boolean privateRepos) {}

    @GetMapping("/projects/settings")
    public ProjectSettings projectSettings() {
        requireOwner();
        return new ProjectSettings(projects.privateReposEnabled());
    }

    @PostMapping("/projects/git")
    public ProjectStore.Project addGit(@RequestBody AddGitRequest req) {
        requireOwner();
        return projects.addGit(req.url(), req.name());
    }

    @PostMapping("/projects/{name}/sync")
    public ProjectStore.Project sync(@PathVariable String name) {
        requireOwner();
        return projects.sync(name);
    }

    @PostMapping("/projects/upload")
    public ProjectStore.Project upload(@RequestParam("name") String name, @RequestParam("file") MultipartFile file) {
        requireOwner();
        return projects.upload(name, file);
    }

    @DeleteMapping("/projects/{name}")
    public void deleteProject(@PathVariable String name) {
        requireOwner();
        projects.delete(name);
    }

    // 대화 목록·안경 띄우기·진행 상황은 저장된 데이터만 다루고 Claude를 부르지 않아 비용이 없으므로 로그인한 사용자면 누구나.
    // (실제로 Claude에게 묻는 /ask·/jobs 시작은 AiService 가 주인 or 내 키 를 확인)

    // ---------- 공통 ----------

    private User requireOwner() {
        User user = requireAllowed();
        if (!ai.isOwner(user.getEmail())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "프로젝트 기능은 아직 서버 주인 계정만 쓸 수 있어요.");
        }
        return user;
    }

    private User requireAllowed() {
        User user = currentUser.require();
        if (!ai.isEnabledFor(user.getEmail())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Claude를 쓰려면 ⋯ → Claude API 키에서 내 Anthropic API 키를 등록해 주세요.");
        }
        return user;
    }

    private static String question(AskRequest req) {
        String q = req.question() == null ? "" : req.question().strip();
        boolean hasImages = req.images() != null && !req.images().isEmpty();
        if (q.isEmpty() && hasImages) q = PHOTO_DEFAULT_QUESTION;
        if (q.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "질문을 입력하세요.");
        if (q.length() > MAX_QUESTION_CHARS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "질문이 너무 길어요(최대 " + MAX_QUESTION_CHARS + "자).");
        }
        return q;
    }

    private AiService.ProjectRef projectRef(String name) {
        if (name == null || name.isBlank()) return null;
        return new AiService.ProjectRef(name, projects.resolveReady(name));
    }
}

package com.integration.survey;

import com.integration.auth.MailService;
import com.integration.domain.User;
import com.integration.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 가입 후 일정 기간이 지난 사용자에게 "만족도 설문" 메일을 딱 1회 보냅니다.
 *
 * <p>매일 한 번 돌며 {@code surveyEmailSentAt == null} 이고 가입이 {@code after-days} 보다
 * 오래된 사용자를 찾아 메일을 보내고, 보낸 사용자는 {@code surveyEmailSentAt} 을 찍어 다시
 * 보내지 않습니다(1인 1회). 보내기에 성공한 사용자만 표시하므로, 메일 실패는 다음 날 다시 시도됩니다.
 *
 * <p>설문 링크({@code app.survey.url})가 비어 있으면 아무 메일도 보내지 않습니다(가드).
 * 운영에서 구글폼 링크가 준비되면 환경변수 {@code SURVEY_URL} 로 넣으세요.
 *
 * <p>주의: 링크를 처음 설정한 뒤 첫 실행에서는 이미 기준일보다 오래된 <b>기존 사용자 전원</b>에게
 * 한꺼번에 나갑니다(각자 1회). 가입이 오래된 사람에게도 "2주" 문구가 나가는 셈이라, 이 점을 감안하세요.
 */
@Component
public class SurveyMailScheduler {

    private static final Logger log = LoggerFactory.getLogger(SurveyMailScheduler.class);

    private final UserRepository users;
    private final MailService mail;
    private final String surveyUrl;
    private final int afterDays;

    public SurveyMailScheduler(UserRepository users,
                               MailService mail,
                               @Value("${app.survey.url:}") String surveyUrl,
                               @Value("${app.survey.after-days:14}") int afterDays) {
        this.users = users;
        this.mail = mail;
        this.surveyUrl = surveyUrl == null ? "" : surveyUrl.trim();
        this.afterDays = afterDays;
    }

    /** 매일 오전 10시(Asia/Seoul). cron 전체를 설정으로 빼 두어 시각을 바꿀 수 있습니다. */
    @Scheduled(cron = "${app.survey.cron:0 0 10 * * *}", zone = "Asia/Seoul")
    public void sendDueSurveys() {
        if (surveyUrl.isBlank()) return;   // 링크 미설정 — 아무것도 보내지 않음

        Instant createdBefore = Instant.now().minus(Duration.ofDays(afterDays));
        List<User> targets = users.findBySurveyEmailSentAtIsNullAndCreatedAtLessThanEqual(createdBefore);
        if (targets.isEmpty()) return;

        int sent = 0;
        for (User user : targets) {
            try {
                mail.sendSatisfactionSurvey(user.getEmail(), user.getName(), surveyUrl);
                // 성공한 뒤에만 표시 — 실패하면 표시 안 되어 다음 날 다시 시도됩니다.
                user.setSurveyEmailSentAt(Instant.now());
                users.save(user);
                sent++;
            } catch (Exception e) {
                // 한 명의 잘못된 주소가 나머지 발송을 막지 않도록 개별로 삼킵니다.
                log.warn("설문 메일 발송 실패 (user {}): {}", user.getId(), e.getMessage());
            }
        }
        log.info("만족도 설문 메일 {}명에게 발송 (대상 {}명)", sent, targets.size());
    }
}

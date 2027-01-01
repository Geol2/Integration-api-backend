package com.integration.auth;

import com.integration.domain.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 회원 탈퇴: 그 사용자의 데이터를 전부 지웁니다(되돌릴 수 없음).
 * 모든 사용자 데이터 테이블은 userId 열로 연결돼 있어서, 엔티티별로 일괄 삭제합니다.
 * 새 사용자 데이터 엔티티를 만들면 여기 USER_TABLES 에도 꼭 추가하세요(처리방침의 '탈퇴 시 즉시 삭제'와 맞추기).
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

    /** userId 열을 가진 엔티티 이름(JPQL). 순서: 자식 → 부모 */
    static final List<String> USER_TABLES = List.of(
            "AiMessage", "AiConversation", "HabitLog", "Habit", "Diary", "Todo", "Note", "Track",
            "PushSubscription", "DeviceToken", "UserApiKey", "RigShift", "Settings", "CalendarFeed", "CalendarExport");

    @PersistenceContext
    private EntityManager em;

    @Transactional
    public void deleteEverything(User user) {
        Long uid = user.getId();
        int total = 0;
        for (String entity : USER_TABLES) {
            total += em.createQuery("delete from " + entity + " e where e.userId = :uid")
                    .setParameter("uid", uid).executeUpdate();
        }
        em.createQuery("delete from EmailVerification e where e.email = :email")
                .setParameter("email", user.getEmail()).executeUpdate();
        em.createQuery("delete from User u where u.id = :uid").setParameter("uid", uid).executeUpdate();
        // 이메일은 남기지 않고 id만
        log.info("회원 탈퇴: 사용자 {} — 데이터 {}행 삭제", uid, total);
    }
}

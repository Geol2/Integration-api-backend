package com.integration.auth;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountDeletionServiceTest {

    /** userId 열을 가진 엔티티가 생기면 탈퇴 삭제 목록에도 있어야 한다(빠지면 탈퇴해도 데이터가 남음). */
    @Test
    void 사용자_데이터_엔티티는_모두_탈퇴_삭제_대상() throws Exception {
        Path domain = Path.of("src/main/java/com/integration/domain");
        List<String> withUserId;
        try (Stream<Path> files = Files.list(domain)) {
            withUserId = files.filter(p -> {
                try {
                    String src = Files.readString(p);
                    return src.contains("@Entity") && src.contains("private Long userId");
                } catch (Exception e) { throw new RuntimeException(e); }
            }).map(p -> p.getFileName().toString().replace(".java", "")).toList();
        }
        assertTrue(withUserId.size() >= 10, "엔티티를 못 찾음: " + withUserId);
        for (String name : withUserId)
            assertTrue(AccountDeletionService.USER_TABLES.contains(name), name + " 이(가) 탈퇴 삭제 목록에 없어요");
    }
}

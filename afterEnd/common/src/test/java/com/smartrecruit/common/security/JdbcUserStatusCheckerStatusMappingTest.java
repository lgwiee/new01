package com.smartrecruit.common.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T222 ①：{@code sys_user.status} → 三态的映射口径。
 *
 * <p>为什么单独测这一层：{@link JdbcUserStatusChecker} 的其余部分（连库、超时、fail-open）
 * 都靠运行期，而"哪个值算禁用"是<b>唯一的业务判断</b>，也是本单最容易写反的一行
 * （写成 {@code status == 1 → DISABLED} 的话，全站正常用户会瞬间被 401 踢下线）。
 * 真实库上这条 SQL 的执行另有一次只读探针取证（见交付报告）。
 */
class JdbcUserStatusCheckerStatusMappingTest {

    @Test
    @DisplayName("status=0 → DISABLED（禁用的唯一判据）")
    void zeroMeansDisabled() {
        assertThat(JdbcUserStatusChecker.mapStatus(0, false))
                .isEqualTo(UserStatusChecker.Status.DISABLED);
    }

    @Test
    @DisplayName("status=1 → ACTIVE（正常用户不能被误杀）")
    void oneMeansActive() {
        assertThat(JdbcUserStatusChecker.mapStatus(1, false))
                .isEqualTo(UserStatusChecker.Status.ACTIVE);
    }

    @Test
    @DisplayName("列为 NULL → ACTIVE（脏数据不按禁用处理，否则会平白锁死账号）")
    void nullMeansActive() {
        assertThat(JdbcUserStatusChecker.mapStatus(0, true))
                .isEqualTo(UserStatusChecker.Status.ACTIVE);
    }

    @Test
    @DisplayName("其它历史脏值（如 2）→ ACTIVE，只认 0 这一个禁用值")
    void otherValuesMeanActive() {
        assertThat(JdbcUserStatusChecker.mapStatus(2, false))
                .isEqualTo(UserStatusChecker.Status.ACTIVE);
    }
}

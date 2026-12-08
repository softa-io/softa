package io.softa.framework.base.utils;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NavIdsTest {

    @Test
    void moduleOf_handlesPrefixedAndBare() {
        assertThat(NavIds.moduleOf("navigation.core-hr.emp.list")).isEqualTo("core-hr");
        assertThat(NavIds.moduleOf("core-hr.emp")).isEqualTo("core-hr");
        assertThat(NavIds.moduleOf("navigation.ai")).isEqualTo("ai");
        assertThat(NavIds.moduleOf(null)).isNull();
        assertThat(NavIds.moduleOf("  ")).isNull();
    }

    @Test
    void moduleOf_prefersTheDeclaredModule() {
        assertThat(NavIds.moduleOf("navigation.home.approvals.create-request.overtime", "overtime"))
                .isEqualTo("overtime");
        assertThat(NavIds.moduleOf("navigation.home.approvals.create-request.overtime", " overtime "))
                .isEqualTo("overtime");
    }

    @Test
    void moduleOf_fallsBackToTheFirstSegmentWhenNoneIsDeclared() {
        assertThat(NavIds.moduleOf("navigation.home.approvals.create-request.leave", null)).isEqualTo("home");
        assertThat(NavIds.moduleOf("navigation.home.approvals.create-request.leave", " ")).isEqualTo("home");
        assertThat(NavIds.moduleOf(null, null)).isNull();
    }
}

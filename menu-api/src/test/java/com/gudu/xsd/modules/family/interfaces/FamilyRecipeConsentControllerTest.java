package com.gudu.xsd.modules.family.interfaces;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gudu.xsd.common.BizException;

import org.junit.jupiter.api.Test;

class FamilyRecipeConsentControllerTest {
    @Test
    void rejectsClientSelectedFamily() throws Exception {
        var json =
                new ObjectMapper()
                        .readTree(
                                "{\"confirmation\":\"x\",\"noticeVersion\":\"v\",\"durationDays\":30,\"familyId\":7}");
        assertThrows(
                BizException.class,
                () ->
                        FamilyRecipeConsentController.requireFields(
                                json, "confirmation", "noticeVersion", "durationDays"));
        var revoke = new ObjectMapper().readTree("{\"version\":1,\"familyId\":7}");
        assertThrows(
                BizException.class,
                () -> FamilyRecipeConsentController.requireFields(revoke, "version"));
    }
}

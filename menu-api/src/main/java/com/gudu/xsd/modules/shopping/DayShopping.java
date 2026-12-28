package com.gudu.xsd.modules.shopping;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

/** 当日采购的业务回执及入口。实际写入由采购服务管理。 */
@Service
@RequiredArgsConstructor
public class DayShopping {
    private final ShoppingService shopping;

    public record Line(long ingredientId, BigDecimal amount, Long unitId) {}
    public record Item(Long id, Long ingredientId, String customName, Integer purchased,
                       BigDecimal purchaseAmount, Long purchaseUnitId, String state) {}
    public record Snapshot(Long listId, String state, List<Item> items) {}
    public record Receipt(boolean created, Snapshot before, Snapshot after, List<Long> addedIds) {}

    public Snapshot read(Long targetListId, boolean lock) {
        return shopping.dayRead(targetListId, lock);
    }

    public java.util.Map<Long,String> validateLines(List<Line> lines) {
        return shopping.dayValidateLines(lines);
    }

    public Receipt append(Long targetListId, List<Line> lines, java.time.LocalDate plannedDate,
                          java.util.Map<Long,String> expectedUnits) {
        return shopping.dayAppend(targetListId, lines, plannedDate, expectedUnits);
    }

    public java.util.Set<Long> elsewhere(Long targetId, java.util.Collection<Long> ingredientIds) {
        return shopping.dayElsewhere(targetId, ingredientIds);
    }

    public void undo(Receipt receipt) {
        shopping.dayUndo(receipt);
    }

    public boolean referencesMenu(Long menuId) {
        return shopping.dayReferencesMenu(menuId);
    }

    // 长度前缀避免字段内容包含分隔符时出现相同摘要。
    static String state(Object... values) {
        StringBuilder s = new StringBuilder();
        for (Object v : values) {
            if (v == null) s.append("-1:");
            else {
                String value = v.toString();
                s.append(value.length()).append(':').append(value);
            }
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

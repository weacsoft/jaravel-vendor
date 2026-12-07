package com.weacsoft.jaravel.vendor.jblade;

import com.weacsoft.jaravel.vendor.utils.memory.MemoryClassLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Bug 修复验证测试。
 * 覆盖：@append/@overwrite 编译、@switch 指令、empty() 数组与 "0"、
 * toJson 控制字符转义、number_format Locale 无关性、old() 语义统一。
 */
class BugFixTest {

    private MemoryClassLoader classLoader;

    @BeforeEach
    void setUp() {
        classLoader = new MemoryClassLoader();
    }

    // ===== BUG-1: @append / @overwrite 编译验证 =====

    @Test
    void testRegisterSectionAppendExists() throws Exception {
        // 验证 BladeTemplate 上存在 registerSectionAppend 方法
        BladeTemplate t = new TestTemplate();
        java.lang.reflect.Method m = BladeTemplate.class.getDeclaredMethod(
                "registerSectionAppend", String.class, String.class);
        assertNotNull(m, "registerSectionAppend 方法应存在");
    }

    @Test
    void testRegisterSectionOverwriteExists() throws Exception {
        java.lang.reflect.Method m = BladeTemplate.class.getDeclaredMethod(
                "registerSectionOverwrite", String.class, String.class);
        assertNotNull(m, "registerSectionOverwrite 方法应存在");
    }

    @Test
    void testAppendOverwriteTemplateCompiles() throws Exception {
        // 验证使用 @append/@overwrite 的模板能正常编译（不再报 cannot find symbol）
        BladeCompiler compiler = new BladeCompiler("templates", classLoader);
        // append-tpl 使用 @append 作为 section 结束指令
        String className = compiler.compile("append-tpl");
        assertNotNull(className, "@append 模板应能编译");
    }

    @Test
    void testOverwriteTemplateCompiles() throws Exception {
        BladeCompiler compiler = new BladeCompiler("templates", classLoader);
        String className = compiler.compile("overwrite-tpl");
        assertNotNull(className, "@overwrite 模板应能编译");
    }

    // ===== BUG-8: @switch 指令 =====

    @Test
    void testSwitchDirectiveCompilesAndRenders() throws Exception {
        BladeEngine engine = new BladeEngine("templates");
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("status", "active");
        String html = engine.render("switch-test", vars);
        assertTrue(html.contains("ACTIVE"), "@switch @case('active') 应输出 ACTIVE");
        assertFalse(html.contains("INACTIVE"), "不应输出 INACTIVE");
        assertFalse(html.contains("UNKNOWN"), "不应输出 UNKNOWN");
    }

    @Test
    void testSwitchDefaultBranch() throws Exception {
        BladeEngine engine = new BladeEngine("templates");
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("status", "pending");
        String html = engine.render("switch-test", vars);
        assertTrue(html.contains("UNKNOWN"), "@default 应输出 UNKNOWN");
        assertFalse(html.contains("ACTIVE"), "不应输出 ACTIVE");
    }

    // ===== BUG-2: empty() 数组与 "0" =====

    @Test
    void testEmptyArray() {
        TestTemplate t = new TestTemplate();
        assertTrue(t.testEmpty(new Object[0]), "empty([]) 应为 true");
        assertFalse(t.testEmpty(new Object[]{1}), "empty([1]) 应为 false");
        assertFalse(t.testEmpty(new int[]{0}), "empty(int[1]) 应为 false（含元素 0）");
        assertTrue(t.testEmpty(new int[0]), "empty(int[0]) 应为 true");
    }

    @Test
    void testEmptyStringZero() {
        TestTemplate t = new TestTemplate();
        assertTrue(t.testEmpty("0"), "empty(\"0\") 应为 true（对齐 PHP）");
        assertTrue(t.testEmpty(""), "empty(\"\") 应为 true");
        assertFalse(t.testEmpty("hello"), "empty(\"hello\") 应为 false");
        assertFalse(t.testEmpty("00"), "empty(\"00\") 应为 false");
    }

    // ===== BUG-3: count() 原生数组 =====

    @Test
    void testCountPrimitiveArray() {
        TestTemplate t = new TestTemplate();
        assertEquals(3, t.testCount(new int[]{1, 2, 3}), "count(int[3]) 应为 3");
        assertEquals(0, t.testCount(new int[0]), "count(int[0]) 应为 0");
        assertEquals(2, t.testCount(new String[]{"a", "b"}), "count(String[2]) 应为 2");
    }

    // ===== BUG-4: toJson 控制字符转义 =====

    @Test
    void testToJsonEscapesControlChars() {
        TestTemplate t = new TestTemplate();
        String json = t.testToJson("line1\nline2");
        assertTrue(json.contains("\\n"), "换行符应转义为 \\n");
        assertFalse(json.contains("\n"), "输出不应包含原始换行符");

        json = t.testToJson("tab\there");
        assertTrue(json.contains("\\t"), "制表符应转义为 \\t");

        json = t.testToJson("quote\"and\\slash");
        assertTrue(json.contains("\\\""), "引号应转义");
        assertTrue(json.contains("\\\\"), "反斜杠应转义");
    }

    @Test
    void testToJsonArray() {
        TestTemplate t = new TestTemplate();
        String json = t.testToJson(new int[]{1, 2, 3});
        assertEquals("[1,2,3]", json, "原生数组应序列化为 JSON 数组");
    }

    // ===== BUG-5: number_format Locale 无关 =====

    @Test
    void testNumberFormatLocaleIndependent() {
        TestTemplate t = new TestTemplate();
        // 无论 JVM 默认 Locale 是什么，number_format 应使用固定格式
        String result = t.testNumberFormat(1234567.891, 2);
        // 使用 Locale.ROOT：分组符为逗号，小数点为点
        assertEquals("1,234,567.89", result,
                "number_format 应使用 Locale.ROOT 格式（逗号分组、点小数）");
    }

    @Test
    void testNumberFormatZeroDecimals() {
        TestTemplate t = new TestTemplate();
        String result = t.testNumberFormat(1234567, 0);
        assertEquals("1,234,567", result, "零小数位应正确分组");
    }

    // ===== BUG-7: old() 语义统一 =====

    @Test
    void testOldStringReturnsEmptyWhenNoSession() {
        TestTemplate t = new TestTemplate();
        // 无 session 数据时 old("key") 应返回空字符串
        assertEquals("", t.testOld("nonexistent"), "old() 无数据时应返回空字符串");
    }

    @Test
    void testOldWithDefaultReturnsDefault() {
        TestTemplate t = new TestTemplate();
        Object result = t.testOld("nonexistent", "fallback");
        assertEquals("fallback", result, "old() 无数据时应返回默认值");
    }

    @Test
    void testOldReadsSession() {
        TestTemplate t = new TestTemplate();
        // 模拟 session 数据
        t.getContext().setVariable("session_name", "Alice");
        String result = t.testOld("name");
        assertEquals("Alice", result, "old() 应从 session 读取值");
    }

    // ===== 辅助：可测试的 BladeTemplate 子类 =====

    private static class TestTemplate extends BladeTemplate {
        @Override
        public void init() {}

        @Override
        public void render(java.io.Writer writer) {}

        // 暴露 protected 方法供测试
        boolean testEmpty(Object obj) { return empty(obj); }
        int testCount(Object obj) { return count(obj); }
        String testToJson(Object obj) {
            // 通过 json_encode 间接测试 toJson
            return json_encode(obj, null);
        }
        String testNumberFormat(Object num, Object... decimals) { return number_format(num, decimals); }
        String testOld(String key) { return old(key); }
        Object testOld(String key, Object def) { return old(key, def); }
    }
}
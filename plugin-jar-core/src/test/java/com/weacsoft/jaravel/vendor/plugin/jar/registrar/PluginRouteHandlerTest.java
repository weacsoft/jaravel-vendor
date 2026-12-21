package com.weacsoft.jaravel.vendor.plugin.jar.registrar;

import com.weacsoft.jaravel.vendor.plugin.jar.annotation.HttpMethod;
import com.weacsoft.jaravel.vendor.plugin.jar.integration.PluginIntegration;
import com.weacsoft.jaravel.vendor.plugin.jar.model.RouteInfo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link PluginRouteHandler} 参数转换与方法查找的回归测试。
 * <p>
 * 修复前：非法布尔值被 Boolean.parseBoolean 静默转成 false；复杂类型兜底返回 String
 * 导致 Method.invoke 抛无意义异常；同名重载方法按声明顺序取第一个，可能绑定到错误签名。
 */
@ExtendWith(MockitoExtension.class)
class PluginRouteHandlerTest {

    @Mock
    private PluginBeanRegistrar beanRegistrar;
    @Mock
    private PluginIntegration integration;

    private PluginRouteHandler handler;

    public static class Payload {
        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    public static class Target {
        public String flag(boolean flag) {
            return String.valueOf(flag);
        }

        public String payload(Payload payload) {
            return payload.getName();
        }

        public String handle(String a) {
            return a;
        }

        public String handle(int a) {
            return String.valueOf(a);
        }
    }

    @BeforeEach
    void setUp() {
        handler = new PluginRouteHandler(beanRegistrar, integration);
    }

    private NativeWebRequest requestWith(String param) {
        NativeWebRequest request = mock(NativeWebRequest.class);
        when(request.getParameter(anyString())).thenReturn(param);
        return request;
    }

    @Test
    void booleanParamAcceptsCaseInsensitiveTrueAndFalse() throws Exception {
        Method method = Target.class.getDeclaredMethod("flag", boolean.class);
        assertArrayEquals(new Object[]{Boolean.TRUE},
                handler.resolveArguments(method, requestWith("TRUE")));
        assertArrayEquals(new Object[]{Boolean.FALSE},
                handler.resolveArguments(method, requestWith("false")));
    }

    @Test
    void booleanParamRejectsNonBooleanValue() throws Exception {
        Method method = Target.class.getDeclaredMethod("flag", boolean.class);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> handler.resolveArguments(method, requestWith("yes")));
        assertTrue(ex.getMessage().contains("布尔参数值非法"));
    }

    @Test
    void complexParamIsDeserializedFromJson() throws Exception {
        Method method = Target.class.getDeclaredMethod("payload", Payload.class);
        Object[] args = handler.resolveArguments(method, requestWith("{\"name\":\"ok\"}"));
        assertEquals("ok", ((Payload) args[0]).getName());
    }

    @Test
    void complexParamReportsTypeInsteadOfSilentlyReturningString() throws Exception {
        Method method = Target.class.getDeclaredMethod("payload", Payload.class);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> handler.resolveArguments(method, requestWith("{\"name\":}")));
        assertTrue(ex.getMessage().contains("无法将请求参数转换为目标类型"));
    }

    @Test
    void overloadedMethodFailsExplicitlyInsteadOfPickingFirst() {
        handler.registerRouteInfo(new RouteInfo("/overload", HttpMethod.GET, "bean", "handle", null));
        ConfigurableApplicationContext ctx = mock(ConfigurableApplicationContext.class);
        when(beanRegistrar.getApplicationContext()).thenReturn(ctx);
        when(ctx.getBean("bean")).thenReturn(new Target());

        NativeWebRequest request = mock(NativeWebRequest.class);
        when(request.getDescription(false)).thenReturn("uri=/overload");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> handler.handleRequest(request));
        assertTrue(ex.getReason().contains("重载"));
    }
}

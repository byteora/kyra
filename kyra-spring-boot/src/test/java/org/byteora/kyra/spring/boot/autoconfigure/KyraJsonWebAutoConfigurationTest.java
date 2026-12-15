package org.byteora.kyra.spring.boot.autoconfigure;

import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.GeneratedReflectors;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.byteora.kyra.json.JsonMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

public class KyraJsonWebAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KyraJsonWebAutoConfiguration.class));

    @BeforeEach
    void setUp() {
        ReflectorRegistry.clear();
        ReflectorRegistry.register(WebUser.class, GeneratedReflectors.load(WebUser.class));
    }

    @Test
    void shouldRegisterJsonMapperAndHttpMessageConverter() {
        contextRunner.run(context -> {
            assertTrue(context.containsBean("kyraJsonMapper"));
            assertTrue(context.containsBean("kyraJsonHttpMessageConverter"));
        });
    }

    @Test
    void converterShouldReadAndWriteUsingKyraJsonMapper() {
        contextRunner.run(context -> {
            KyraJsonHttpMessageConverter converter = context.getBean(KyraJsonHttpMessageConverter.class);

            WebUser user = (WebUser) converter.read(WebUser.class, WebUser.class,
                    new TestHttpInputMessage("{\"name\":\"web\",\"age\":9}"));
            assertEquals("web", user.name);
            assertEquals(9, user.age);

            TestHttpOutputMessage outputMessage = new TestHttpOutputMessage();
            converter.write(user, WebUser.class, MediaType.APPLICATION_JSON, outputMessage);

            assertEquals("{\"name\":\"web\",\"age\":9}", outputMessage.body());
        });
    }

    @Test
    void inheritedRequestTypesResolveAgainstTheConcreteController() throws Exception {
        var converter = new KyraJsonHttpMessageConverter(JsonMapper.builder().build());
        var single = RequestHandler.class.getDeclaredMethod("save", Object.class).getGenericParameterTypes()[0];
        var batch = RequestHandler.class.getDeclaredMethod("saveAll", List.class).getGenericParameterTypes()[0];
        String json = "{\"name\":\"web\",\"age\":9}";
        var user = assertInstanceOf(WebUser.class,
                converter.read(single, UserHandler.class, new TestHttpInputMessage(json)));
        assertEquals("web", user.name);
        var users = (List<?>) converter.read(batch, UserHandler.class, new TestHttpInputMessage("[" + json + "]"));
        assertEquals(9, assertInstanceOf(WebUser.class, users.getFirst()).age);
    }

    private static class RequestHandler<T> {
        void save(T user) {}
        void saveAll(List<T> users) {}
    }

    private static final class UserHandler extends RequestHandler<WebUser> {}

    @Test
    void converterDelegatesToStreamWriter() throws Exception {
        JsonMapper mapper = mock(JsonMapper.class);
        var converter = new KyraJsonHttpMessageConverter(mapper);
        var output = new TestHttpOutputMessage();
        var user = new WebUser();
        converter.write(user, WebUser.class, MediaType.APPLICATION_JSON, output);
        verify(mapper).writeTo(output.getBody(), user);
    }

    @Test
    void rejectsMalformedJsonWithoutClosingRequestStream() {
        var converter = new KyraJsonHttpMessageConverter(JsonMapper.builder().build());
        assertThrows(HttpMessageNotReadableException.class, () -> converter.read(WebUser.class, WebUser.class,
                new TestHttpInputMessage("{invalid}")));
    }

    @Test
    void shouldUseCustomJsonMapperBean() {
        JsonMapper customMapper = JsonMapper.builder().includeNulls(false).build();

        contextRunner
                .withBean(JsonMapper.class, () -> customMapper)
                .run(context -> assertEquals(customMapper, context.getBean(JsonMapper.class)));
    }

    @Reflect
    public static final class WebUser {
        public String name;
        public int age;
    }

    private record TestHttpInputMessage(String json) implements HttpInputMessage {
        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)) {
                @Override
                public byte[] readAllBytes() {
                    throw new AssertionError("Request must be parsed from the stream");
                }

                @Override
                public void close() {
                    throw new AssertionError("Spring owns the request stream");
                }
            };
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }
    }

    private static final class TestHttpOutputMessage implements HttpOutputMessage {
        private final ByteArrayOutputStream body = new ByteArrayOutputStream() {
            @Override
            public void close() {
                throw new AssertionError("Spring owns the response stream");
            }
        };

        @Override
        public OutputStream getBody() {
            return body;
        }

        @Override
        public HttpHeaders getHeaders() {
            return new HttpHeaders();
        }

        String body() {
            return body.toString(StandardCharsets.UTF_8);
        }
    }
}

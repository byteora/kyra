package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.core.runtime.AnnotationMeta;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.xml.SqlCommandType;

import java.util.Objects;
import java.util.function.Supplier;

public final class SqlExecutionContext {
    private static final AnnotationMeta[] NO_ANNOTATIONS = new AnnotationMeta[0];

    private final SqlExecutor sqlExecutor;
    private final Class<?> mapperType;
    private final String statementId;
    private final SqlCommandType commandType;
    private final Paging paging;
    private final Supplier<SqlRequest> countRequest;
    private final AnnotationMeta[] mapperMethodAnnotations;
    private final boolean interceptorEnabled;

    private SqlExecutionContext(Builder builder) {
        this.sqlExecutor = builder.sqlExecutor;
        this.mapperType = builder.mapperType;
        this.statementId = builder.statementId;
        this.commandType = builder.commandType;
        this.paging = builder.paging;
        this.countRequest = builder.countQuery == null ? builder.countRequest : lazyCount(sqlExecutor, builder.countQuery);
        // The supplied array originates from generated mapper code and is treated as immutable, so it
        // is referenced directly here; external reads are protected by cloning in the getter.
        this.mapperMethodAnnotations = builder.mapperMethodAnnotations == null || builder.mapperMethodAnnotations.length == 0
                ? NO_ANNOTATIONS
                : builder.mapperMethodAnnotations;
        this.interceptorEnabled = builder.interceptorEnabled;
    }

    public static Builder builder(SqlCommandType commandType) {
        return new Builder(commandType);
    }

    public static SqlExecutionContext select(SqlExecutor sqlExecutor) {
        return builder(SqlCommandType.SELECT).sqlExecutor(sqlExecutor).build();
    }

    public static SqlExecutionContext update(SqlExecutor sqlExecutor) {
        return builder(SqlCommandType.UPDATE).sqlExecutor(sqlExecutor).build();
    }

    public SqlExecutionContext withSqlExecutor(SqlExecutor sqlExecutor) {
        return this.sqlExecutor == sqlExecutor ? this : toBuilder().sqlExecutor(sqlExecutor).build();
    }

    public SqlExecutionContext withoutInterceptors() {
        return interceptorEnabled ? toBuilder().interceptorEnabled(false).build() : this;
    }

    private Builder toBuilder() {
        Builder copy = builder(commandType)
                .sqlExecutor(sqlExecutor)
                .mapper(mapperType, statementId)
                .paging(paging)
                .annotations(mapperMethodAnnotations)
                .interceptorEnabled(interceptorEnabled);
        copy.countRequest = countRequest;
        return copy;
    }

    public SqlExecutor getSqlExecutor() {
        return sqlExecutor;
    }

    public Class<?> getMapperType() {
        return mapperType;
    }

    public String getMapperClassName() {
        return mapperType == null ? null : mapperType.getName();
    }

    public String getStatementId() {
        return statementId;
    }

    public SqlCommandType getCommandType() {
        return commandType;
    }

    public Paging getPaging() {
        return paging;
    }

    /** Original, pre-interceptor count for custom paging implementations. */
    public SqlRequest getCountRequest() {
        return countRequest == null ? null : countRequest.get();
    }

    public boolean isInterceptorEnabled() {
        return interceptorEnabled;
    }

    public AnnotationMeta[] getMapperMethodAnnotations() {
        return mapperMethodAnnotations.length == 0 ? NO_ANNOTATIONS : mapperMethodAnnotations.clone();
    }

    public AnnotationMeta getMapperMethodAnnotation(String annotationType) {
        if (annotationType == null || annotationType.isBlank()) {
            return null;
        }
        for (AnnotationMeta annotationMeta : mapperMethodAnnotations) {
            if (annotationType.equals(annotationMeta.type())) {
                return annotationMeta;
            }
        }
        return null;
    }

    public AnnotationMeta getMapperMethodAnnotation(Class<?> annotationType) {
        Objects.requireNonNull(annotationType, "annotationType");
        return getMapperMethodAnnotation(annotationType.getName());
    }

    public static final class Builder {
        private final SqlCommandType commandType;
        private SqlExecutor sqlExecutor;
        private Class<?> mapperType;
        private String statementId;
        private Paging paging;
        private Supplier<SqlRequest> countRequest;
        private QueryDefinition countQuery;
        private AnnotationMeta[] mapperMethodAnnotations = NO_ANNOTATIONS;
        private boolean interceptorEnabled = true;

        private Builder(SqlCommandType commandType) {
            this.commandType = Objects.requireNonNull(commandType, "commandType");
        }

        public Builder sqlExecutor(SqlExecutor sqlExecutor) {
            this.sqlExecutor = sqlExecutor;
            return this;
        }

        public Builder mapper(Class<?> mapperType, String statementId) {
            this.mapperType = mapperType;
            this.statementId = statementId;
            return this;
        }

        public Builder paging(Paging paging) {
            this.paging = paging;
            return this;
        }

        public Builder countRequest(SqlRequest countRequest) {
            this.countRequest = countRequest == null ? null : () -> countRequest;
            this.countQuery = null;
            return this;
        }

        /** Defer the legacy model rewrite until a custom paging implementation requests it. */
        public Builder countQuery(QueryDefinition definition) {
            this.countQuery = definition;
            this.countRequest = null;
            return this;
        }

        public Builder annotations(AnnotationMeta[] mapperMethodAnnotations) {
            this.mapperMethodAnnotations = mapperMethodAnnotations;
            return this;
        }

        public Builder interceptorEnabled(boolean interceptorEnabled) {
            this.interceptorEnabled = interceptorEnabled;
            return this;
        }

        public SqlExecutionContext build() {
            return new SqlExecutionContext(this);
        }
    }

    private static Supplier<SqlRequest> lazyCount(SqlExecutor executor, QueryDefinition query) {
        return new Supplier<>() {
            private SqlRequest request;

            @Override
            public synchronized SqlRequest get() {
                if (request == null) {
                    request = executor.getSqlGenerator().rewriteCount(query, executor.getDbType());
                }
                return request;
            }
        };
    }
}

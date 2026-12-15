package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.query.Conditions;
import org.byteora.kyra.orm.query.Expressions;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.UpdateAssignment;
import org.byteora.kyra.orm.query.UpdateDefinition;
import org.byteora.kyra.orm.query.WhereDefinition;
import org.byteora.kyra.orm.runtime.dialect.SqlDialect;
import org.byteora.kyra.orm.runtime.dialect.SqlDialects;

import java.util.ArrayList;
import java.util.List;

public interface SqlGenerator {
    /**
     * Dialect used for rendering and for deriving count/page SQL after interception.
     * Generators with a custom registry (including decorators) should expose it here.
     */
    default SqlDialect dialect(DbType dbType) {
        return SqlDialects.dialect(dbType);
    }

    SqlRequest renderQuery(QueryDefinition definition, DbType dbType);

    SqlRequest renderSelect(Table<?> table, WhereDefinition whereDefinition, DbType dbType);

    SqlRequest renderDelete(Table<?> table, WhereDefinition whereDefinition, DbType dbType);

    SqlRequest renderUpdate(Table<?> table, UpdateDefinition updateDefinition, DbType dbType);

    /** Preserve custom UPDATE rendering, including transformed or reordered bindings. */
    default SqlRequest renderUpdateById(Table<?> table, List<String> columns, List<Object> values,
                                        Object id, DbType dbType) {
        var assignments = new ArrayList<UpdateAssignment>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            assignments.add(new UpdateAssignment(table.columnRef(columns.get(i)), Expressions.literal(values.get(i))));
        }
        var where = new WhereDefinition(Conditions.eq(table.idColumn(), id), List.of(), null, null);
        return renderUpdate(table, new UpdateDefinition(assignments, where), dbType);
    }

    default SqlRequest renderInsert(Table<?> table, List<String> columns, List<Object> args, DbType dbType) {
        throw new SqlExecutorException("Insert render is not supported by generator: " + getClass().getName());
    }

    /** Counts rows of the DSL result (groups if grouped), ignoring its outer limit and offset. */
    default SqlRequest rewriteCount(QueryDefinition definition, DbType dbType) {
        throw new SqlExecutorException("Count rewrite is not supported by generator: " + getClass().getName());
    }
}

# Kyra changes

## 1.3.1

- JDBC row mapping requires an exact, case-sensitive column label for `@Alias` fields, with no
  fallback. Other fields prefer exact names, then case-insensitive names, then snake_case.
  Ties use the first column in the result set, even if it is null.
- Disabled `in` and `notIn` predicates now skip collection access, so `in(ids != null, column, ids)`
  safely omits the condition when `ids` is null.
- Spring Boot registers generated mappers through their `SqlExecutor` constructor. This lets
  Spring AOT and GraalVM native images process them.

## 1.3.0

- Added `org.byteora:kyra-bom` for all ten runtime, processor and integration artifacts.
  Import it on both `implementation` and `annotationProcessor` in Gradle.
- The ORM processor now generates mapper factories, a service index per module, and class-file
  bindings for Quarkus. `MapperRegistry` creates mappers without reflective construction. Spring
  Boot and Quarkus prefer indexed registrations within the configured packages.
- Added immutable `SqlConfiguration` settings. Existing JDBC constructors and setters remain
  supported. Interception and ordered batch preparation now share a pipeline. Count rewriting
  can request projection metadata without depending on a concrete executor.
- Query definitions snapshot their lists and built-in predicates. ORM and JSON reuse structural
  reflector plans while retaining separate column, generic and serialization policies.
- Migration: rebuild all mapper modules with the matching processor. Merge service descriptors
  when shading JARs. `SqlRequest.argsView()` is deprecated and returns a copy; use `arg(i)`
  for indexed reads and `withArgs(...)` to replace bindings.

## 1.2.1

- Guarded mapper updates and deletes reject provably unrestricted built-in predicates such as
  empty `NOT IN`. Explicit `deleteAll()` and `updateAll(...)` remain available.
- `seek` no longer modifies the original query. A null cursor restarts pagination. Joins and
  groups require `slice` or an explicit unique ordering and cursor predicate.
- A write uses one consistent reflector, id slot and column plan, including generated-key assignment.
- Excel row streaming now preserves sparse coordinates, inline rich text and whitespace in string
  results. Both readers share relationship resolution, value decoding and coordinate validation.
- Gradle examples track mapper XML as compiler input. Aligned dependency examples and JDBC
  debug logging configuration with `org.byteora.kyra.orm.runtime.jdbc.JdbcSqlLog`.

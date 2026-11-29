# Acme Engineering Standards (sample knowledge base file)

This file is a demo of company-specific knowledge that no public model can know.
Ask the Tech Mentor about it after uploading, then compare with a general question.

## Java conventions

- We use Java 21 LTS and Spring Boot 3.5.
- DTOs are Java records. JPA entities are never returned from REST controllers.
- Dependency injection is by constructor only. Field injection with @Autowired is rejected in code review.
- Optional is used only as a return type, never as a field or a method parameter.
- Every public service method that changes data is annotated with @Transactional at the service layer, never in controllers.
- Logging uses SLF4J with parameterized messages. We never concatenate strings in log calls.
- Exceptions: business errors extend AcmeBusinessException; they are translated to HTTP 422 by a global @RestControllerAdvice.

## Database conventions (PostgreSQL 16)

- Table and column names use snake_case, and table names are singular: customer, sales_order.
- Primary keys are named id and use bigint generated always as identity. We do not use UUIDs as primary keys unless data is created offline.
- Every table has created_at and updated_at columns of type timestamptz. We never use timestamp without time zone.
- Money is stored as numeric(12,2) and never as float or double.
- Index names follow idx_<table>_<columns>, unique constraints follow uq_<table>_<columns>, foreign keys follow fk_<table>_<referenced_table>.
- Schema changes are made only with Flyway migrations (V<number>__<description>.sql). Hibernate ddl-auto must be set to validate in every environment except local tests.
- Every foreign key column must have an index. Slow queries over 200 ms are reviewed with EXPLAIN (ANALYZE, BUFFERS) before release.

## Review checklist

1. Does every new endpoint have an integration test using Testcontainers?
2. Are there any N+1 queries? Check the SQL log in the test.
3. Is every new column nullable only when there is a real business reason?
4. Is a new index justified by a real query, and is it covered by a Flyway migration?

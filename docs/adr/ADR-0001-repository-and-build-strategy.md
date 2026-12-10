# ADR-0001: Repository and Build Strategy

**Status:** Proposed

## Context

FlowTrade is a distributed trading platform consisting of multiple independently deployable Java services.

The project needs a repository and build strategy that supports independent service development, testing, packaging and deployment, while keeping engineering overhead manageable for a small team.

## Constraints

- Java 21 LTS is the initial Java baseline.
- Services must have independent deployment artifacts.
- Service boundaries and data ownership must remain explicit.
- The build must be reproducible across developer machines and CI.
- The repository should support future growth without unnecessary complexity.

## Options considered

### Repository strategy

- Monorepo
- Polyrepo

### Build system

- Gradle
- Maven

## Decision

- Use a monorepo initially.
- Use Gradle with Kotlin DSL.
- Use the Gradle Wrapper for reproducible builds.
- Use Java 21 toolchains.
- Keep service build and dependency boundaries explicit.

## Consequences

### Positive

- Centralized repository management.
- Easier cross-service contract changes.
- Shared CI conventions.
- Independent service artifacts remain possible.

### Trade-offs

- Repository-level changes may affect multiple services.
- Gradle introduces additional build configuration concepts.
- Build logic must be kept simple and maintainable.

## Revisit conditions

Reconsider this decision if repository size, team ownership, CI performance, release coordination or access-control requirements create significant friction.
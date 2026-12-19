---
name: ecc-project-development
description: Working with the ECC (OpenCode) codebase — repository structure, agent/skill/command development, contribution workflow, testing patterns, and release processes. Use when contributing to ECC itself or building plugins/integrations for OpenCode.
metadata:
  origin: ECC
---

# ECC Project Development

Comprehensive guide for developing, testing, and contributing to the ECC (OpenCode) codebase. Covers repository architecture, agent/skill/command creation, testing standards, and release workflows.

## When to Activate

- Contributing to the ECC repository (agents, skills, commands, hooks, rules)
- Building OpenCode plugins or integrations
- Setting up a development environment for ECC
- Reviewing ECC pull requests
- Creating new agents, skills, or commands for OpenCode
- Understanding ECC's internal architecture

---

## 1. Repository Structure

```
ECC/
├── agents/              # 72 specialized subagents (TypeScript)
│   ├── planner.ts
│   ├── code-reviewer.ts
│   └── ...
├── skills/              # 329 workflow skills (Markdown + optional scripts)
│   ├── vue-patterns/
│   │   └── SKILL.md
│   └── ...
├── commands/            # 99 slash commands (legacy compatibility)
├── hooks/               # Trigger-based automations
├── rules/               # Always-follow guidelines (common + per-language)
├── scripts/             # Cross-platform Node.js utilities
├── mcp-configs/         # 14 MCP server configurations
├── tests/               # Test suite (Vitest + Playwright)
├── src/                 # Core OpenCode source (TypeScript)
├── plugins/             # Plugin system (devin, etc.)
├── docs/                # Documentation
├── examples/            # Example configurations
├── manifests/           # Plugin/agent manifests
├── schemas/             # JSON schemas for validation
├── scaffolds/           # Project scaffolding templates
├── workflows/           # CI/CD workflows
└── config/              # Configuration files
```

### Key Directories for Contributors

| Directory | Purpose | When to Modify |
|-----------|---------|----------------|
| `agents/` | Subagent implementations | Adding new specialized agents |
| `skills/` | Workflow skills (primary surface) | Adding new domain knowledge |
| `commands/` | Slash commands (legacy) | Only for migration/compatibility |
| `hooks/` | Event-driven automations | Adding automated workflows |
| `rules/` | Coding standards | Updating language-specific rules |
| `scripts/` | Build/test utilities | Adding cross-platform tooling |

---

## 2. Development Environment Setup

### Prerequisites

- **Node.js** ≥ 20 (check `.tool-versions` or `.nvmrc`)
- **pnpm** ≥ 9 (preferred) or npm/yarn
- **Git** with conventional commits
- **Playwright** browsers for E2E tests

### Installation

```bash
# Clone and install
git clone https://github.com/affaan-m/ECC
cd ECC
pnpm install

# Verify setup
pnpm run build
pnpm run test
```

### Environment Variables

Copy `.env.example` to `.env` and configure:

```bash
cp .env.example .env
# Edit .env with your API keys, etc.
```

Required for full functionality:
- `ANTHROPIC_API_KEY` or `OPENAI_API_KEY` — LLM provider
- `GITHUB_TOKEN` — For GitHub operations

---

## 3. Contribution Workflow

### 1. Plan (Required for Complex Changes)

Use the **planner agent** for non-trivial features:

```bash
# In OpenCode
> Use the planner agent to design: "Add a new agent for GraphQL schema review"
```

### 2. TDD (Mandatory)

Follow **Test-Driven Development** with 80%+ coverage:

```bash
# 1. Write failing test (RED)
# 2. Implement minimal solution (GREEN)
# 3. Refactor & verify coverage (IMPROVE)

pnpm run test:watch  # During development
pnpm run test:coverage  # Final verification
```

### 3. Code Review

**Always** run code-reviewer agent after changes:

```bash
> Use the code-reviewer agent on my recent changes
```

Address all CRITICAL/HIGH issues before committing.

### 4. Security Review

For security-sensitive changes (auth, secrets, input handling):

```bash
> Use the security-reviewer agent on my recent changes
```

### 5. Commit & PR

**Commit Format** (Conventional Commits):
```
<type>: <description>

Types: feat, fix, refactor, docs, test, chore, perf, ci
```

Examples:
```
feat: add GraphQL schema validation agent
fix: resolve memory leak in session manager
docs: update agent creation guide
```

**PR Requirements**:
- All tests pass (80%+ coverage)
- No security vulnerabilities
- Comprehensive PR description with test plan
- Linked issues (if applicable)

---

## 4. Creating New Agents

### Agent Structure

```
agents/
└── my-new-agent.ts
```

### Agent Template

```typescript
// agents/my-new-agent.ts
import { Agent } from "../src/agent/types";

export const myNewAgent: Agent = {
  name: "my-new-agent",
  description: "Brief description of what this agent does",
  version: "1.0.0",
  
  // When this agent should be invoked
  whenToUse: [
    "Condition 1",
    "Condition 2",
  ],
  
  // System prompt defining behavior
  systemPrompt: `
    You are a specialized agent for [domain].
    
    ## Your Expertise
    - Specific capability 1
    - Specific capability 2
    
    ## Workflow
    1. Step one
    2. Step two
    
    ## Output Format
    Provide structured output with...
  `,
  
  // Tools the agent can use
  tools: ["read", "write", "edit", "grep", "glob", "shell", "execute"],
  
  // Optional: model preference
  model: "anthropic/claude-sonnet-4",
  
  // Optional: sub-agents this agent can delegate to
  subagents: ["code-reviewer", "security-reviewer"],
};
```

### Agent Registration

Agents are auto-discovered from `agents/*.ts`. No manual registration needed.

### Testing Agents

```typescript
// tests/agents/my-new-agent.test.ts
import { describe, it, expect } from "vitest";
import { runAgent } from "../src/test-utils";

describe("my-new-agent", () => {
  it("handles basic task", async () => {
    const result = await runAgent("my-new-agent", "Analyze this code...");
    expect(result).toContain("expected output");
  });
});
```

---

## 5. Creating New Skills

### Skill Structure

```
skills/
└── my-new-skill/
    ├── SKILL.md           # Required: Main skill documentation
    ├── config.json        # Optional: Configuration schema
    ├── scripts/           # Optional: Helper scripts
    │   └── helper.ts
    └── references/        # Optional: Reference materials
        └── guide.md
```

### Skill Template (SKILL.md)

```markdown
---
name: my-new-skill
description: One-line description of when this skill activates and what it covers
metadata:
  origin: ECC
---

# Skill Title

Brief overview of the skill's purpose and scope.

## When to Activate

- Specific trigger condition 1
- Specific trigger condition 2
- User asks about [topic]

## Core Concepts

### Concept 1

Explanation with code examples.

### Concept 2

More details...

## Workflows

### Workflow Name

Step-by-step process:

1. Step one
2. Step two
3. Step three

## Best Practices

- Practice 1
- Practice 2

## Anti-Patterns

| Anti-Pattern | Why It's Wrong | The Fix |
|-------------|---------------|---------|
| Bad pattern | Explanation | Correct approach |

## Related Skills

- `related-skill-1` — Brief description
- `related-skill-2` — Brief description
```

### Skill Configuration (config.json)

```json
{
  "activation": {
    "keywords": ["keyword1", "keyword2"],
    "filePatterns": ["**/*.ts", "**/*.vue"],
    "alwaysActive": false
  },
  "settings": {
    "option1": "default-value",
    "option2": true
  }
}
```

---

## 6. Creating New Commands (Legacy)

> **Note**: `skills/` is the canonical workflow surface. Only add commands for migration/compatibility shims.

### Command Structure

```
commands/
└── my-command.md
```

### Command Template

```markdown
---
name: my-command
description: Brief description
category: development
---

# /my-command

Usage: `/my-command [args]`

## Description

What this command does.

## Arguments

| Arg | Required | Description |
|-----|----------|-------------|
| arg1 | Yes | Description |
| arg2 | No | Description (default: value) |

## Examples

\`\`\`
/my-command arg1 --arg2 value
\`\`\`
```

---

## 7. Testing Standards

### Test Stack

- **Vitest** — Unit & integration tests
- **Playwright** — E2E tests
- **@vitest/coverage-v8** — Coverage reporting

### Test Organization

```
tests/
├── unit/              # Pure function/component tests
├── integration/       # API, database, cross-module tests
├── e2e/               # Playwright critical user flows
├── agents/            # Agent-specific tests
├── skills/            # Skill validation tests
└── fixtures/          # Shared test data
```

### Coverage Requirements

```bash
# Run with coverage
pnpm run test:coverage

# Minimum thresholds (enforced in CI)
# - Statements: 80%
# - Branches: 80%
# - Functions: 80%
# - Lines: 80%
```

### Writing Tests

```typescript
// tests/unit/my-utility.test.ts
import { describe, it, expect, beforeEach, vi } from "vitest";
import { myFunction } from "../../src/utils/my-utility";

describe("myFunction", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("handles normal case", () => {
    expect(myFunction("input")).toBe("expected");
  });

  it("handles edge case", () => {
    expect(myFunction("")).toBe("default");
  });

  it("throws on invalid input", () => {
    expect(() => myFunction(null)).toThrow("Invalid input");
  });
});
```

### E2E Tests

```typescript
// tests/e2e/user-flow.test.ts
import { test, expect } from "@playwright/test";

test("user can create and run agent", async ({ page }) => {
  await page.goto("/");
  await page.click('[data-testid="new-agent"]');
  await page.fill('[data-testid="agent-name"]', "test-agent");
  await page.click('[data-testid="create"]');
  await expect(page.locator('[data-testid="agent-list"]')).toContainText("test-agent");
});
```

---

## 8. Code Quality Standards

### TypeScript

- **Strict mode** enabled (`tsconfig.json`)
- **No `any`** — Use proper types or `unknown`
- **Explicit return types** for public functions
- **Immutability** — Prefer `readonly`, `ReadonlyArray`, `const` assertions

```typescript
// Good
interface Config {
  readonly apiUrl: string;
  readonly timeout: number;
}

function createConfig(url: string): Config {
  return { apiUrl: url, timeout: 5000 } as const;
}

// Avoid
function createConfig(url: any) {
  return { apiUrl: url, timeout: 5000 };
}
```

### Error Handling

```typescript
// Always handle errors explicitly
async function fetchData(url: string): Promise<Result<Data, Error>> {
  try {
    const response = await fetch(url);
    if (!response.ok) {
      return err(new Error(`HTTP ${response.status}`));
    }
    return ok(await response.json());
  } catch (e) {
    return err(e instanceof Error ? e : new Error(String(e)));
  }
}

// Never silently swallow
// BAD: try { ... } catch { }
// GOOD: try { ... } catch (e) { logger.error(e); throw e; }
```

### File Organization

- **200-400 lines** typical, **800 max**
- Organize by **feature/domain**, not by type
- High cohesion, low coupling
- One default export per file (preferred)

---

## 9. Common Development Tasks

### Running Tests

```bash
# All tests
pnpm run test

# Watch mode
pnpm run test:watch

# Coverage report
pnpm run test:coverage

# Specific test file
pnpm run test -- tests/unit/my-test.test.ts

# E2E only
pnpm run test:e2e
```

### Building

```bash
# Development build
pnpm run build

# Production build
pnpm run build:prod

# Type checking only
pnpm run typecheck
```

### Linting & Formatting

```bash
# Lint
pnpm run lint

# Format (Prettier)
pnpm run format

# Check formatting
pnpm run format:check
```

### Running OpenCode Locally

```bash
# Development mode
pnpm run dev

# With specific config
pnpm run dev -- --config ./my-config.json
```

---

## 10. Debugging

### Agent Debugging

```bash
# Run agent with verbose logging
DEBUG=opencode:agent pnpm run dev

# Test specific agent
pnpm run test:agent -- --agent=code-reviewer
```

### Skill Debugging

```bash
# List active skills
pnpm run skills:list

# Test skill activation
pnpm run skills:test -- --skill=vue-patterns
```

### Logs

- Development logs: `~/.local/share/opencode/logs/`
- Session logs: `~/.local/share/opencode/sessions/`
- Build output: `dist/`

---

## 11. Release Process

### Versioning

- **Semantic Versioning** (SemVer)
- Version in `VERSION` file and `package.json`

### Release Checklist

- [ ] All tests pass (80%+ coverage)
- [ ] No security vulnerabilities (`pnpm audit`)
- [ ] CHANGELOG.md updated
- [ ] VERSION bumped
- [ ] Release notes drafted

### Publishing

```bash
# Create release (maintainers only)
pnpm run release

# This will:
# 1. Run full test suite
# 2. Build production bundle
# 3. Create git tag
# 4. Publish to npm
# 5. Create GitHub release
```

---

## 12. Architecture Overview

### Core Systems

| System | Location | Description |
|--------|----------|-------------|
| Agent Runtime | `src/agent/` | Agent execution, delegation, communication |
| Skill Engine | `src/skill/` | Skill loading, activation, composition |
| Command Parser | `src/command/` | Slash command parsing (legacy) |
| Hook System | `src/hooks/` | Event-driven automation |
| Session Manager | `src/session/` | Session state, persistence |
| Tool Registry | `src/tool/` | Tool discovery, execution, permissions |
| MCP Client | `src/mcp/` | Model Context Protocol integration |

### Data Flow

```
User Input → Session → Agent/Skill Selection → Tool Execution → Response
                ↓
         Hook System (PreToolUse, PostToolUse, Stop, etc.)
                ↓
         Persistence (session, memory, config)
```

---

## 13. Useful Commands Reference

| Command | Description |
|---------|-------------|
| `pnpm run test` | Run all tests |
| `pnpm run test:watch` | Watch mode for TDD |
| `pnpm run test:coverage` | Coverage report |
| `pnpm run build` | Build project |
| `pnpm run typecheck` | TypeScript checking |
| `pnpm run lint` | ESLint |
| `pnpm run format` | Prettier format |
| `pnpm run dev` | Start OpenCode in dev mode |
| `pnpm run release` | Create release (maintainers) |

---

## 14. Getting Help

- **Documentation**: `docs/` directory
- **Architecture**: `AGENTS.md` (this repo's agent instructions)
- **Issues**: GitHub Issues for bugs/features
- **Discussions**: GitHub Discussions for questions

---

## Related Skills

- `typescript` — TypeScript best practices
- `tdd-workflow` — Test-driven development discipline
- `code-reviewer` — Code quality review patterns
- `security-reviewer` — Security vulnerability detection
- `api-design` — API design principles for plugins
- `documentation-lookup` — Finding docs via Context7
# Fermata Media Player - Audit Plan

**Project**: Fermata Media Player (Android)
**Role**: Tech Lead / Software Architect overseeing Coder Agent audit
**Date**: 2026-09-18

---

## 1. Project Overview

| Aspect | Details |
|--------|---------|
| **Type** | Audio/Video/TV Player with folder/playlist organization |
| **Architecture** | Modular (Dynamic Feature Modules) + Addon System |
| **Languages** | Java 17 (no Kotlin) |
| **Min/Target SDK** | 23 / 35 |
| **Build** | Gradle 8.13.1, AGP 8.13.1 |
| **Engines** | MediaPlayer, ExoPlayer, VLC (pluggable) |
| **Platforms** | Mobile, Android Auto, Android TV |
| **Modules** | 12 dynamic features (cast, chat, exoplayer, felex, gdrive, mlkit, sftp, smb, tv, vlc, web, whisper) |

---

## 2. Audit Scope & Objectives

### Primary Goals
- [ ] **Architecture Review**: Modularity, separation of concerns, extensibility
- [ ] **Code Quality**: Maintainability, patterns, anti-patterns, technical debt
- [ ] **Security**: Permissions, data handling, network, crypto
- [ ] **Performance**: Memory, battery, startup, media pipeline
- [ ] **Build & CI**: Reproducibility, dependency management, signing
- [ ] **Testing**: Unit, integration, UI test coverage & quality
- [ ] **Documentation**: Architecture docs, API docs, onboarding

### Non-Goals
- Feature development
- UI/UX redesign
- Refactoring (only identification)

---

## 3. Audit Phases

### Phase 1: Architecture & Structure (Week 1)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 1.1 Module dependency graph analysis | Mermaid diagram + circular dep report | Coder |
| 1.2 Addon system design review | Architecture decision record (ADR) | Coder → Lead review |
| 1.3 Media engine abstraction evaluation | Comparison matrix + gap analysis | Coder |
| 1.4 Dynamic feature module strategy | Cost/benefit analysis per module | Coder |
| 1.5 Gradle build architecture review | Build performance + config drift report | Coder |

**Acceptance Criteria**: No circular deps, clear module boundaries, addon system documented, build < 5 min clean

---

### Phase 2: Code Quality Deep Dive (Week 2)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 2.1 Static analysis (SpotBugs, PMD, Checkstyle) | Baseline report + trend | Coder |
| 2.2 Code complexity metrics (cyclomatic, cognitive) | Per-module heatmap | Coder |
| 2.3 Duplicate code detection | Deduplication candidates | Coder |
| 2.4 API surface review (public/protected) | Breaking change risk matrix | Coder |
| 2.5 Resource/XML bloat analysis | Unused resources, oversized layouts | Coder |
| 2.6 ProGuard/R8 config audit | Shrinking effectiveness | Coder |

**Acceptance Criteria**: Zero critical SpotBugs, complexity < 15 per method, < 5% dup lines, R8 shrinking > 30%

---

### Phase 3: Media Pipeline & Performance (Week 2-3)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 3.1 Engine initialization & switching latency | Benchmark: cold/warm start per engine | Coder |
| 3.2 Memory profiling (LeakCanary + Profiler) | Leak report + heap dump analysis | Coder |
| 3.3 Battery impact (MediaSession, wakelocks) | Power profile per playback scenario | Coder |
| 3.4 Audio focus & notification handling | Compliance matrix vs Android guidelines | Coder |
| 3.5 Subtitle/audio track switching | Latency + sync accuracy measurements | Coder |
| 3.6 Large library scan performance | Indexing time for 10k/50k/100k files | Coder |

**Acceptance Criteria**: Cold start < 2s, no leaks > 1MB, battery < 5%/hr playback, track switch < 200ms

---

### Phase 4: Security & Privacy (Week 3)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 4.1 Permission audit (manifest + runtime) | Minimal permission justification doc | Coder |
| 4.2 Network traffic analysis (cleartext, cert pinning) | PCAP + findings | Coder |
| 4.3 Storage: scoped storage compliance | File access pattern audit | Coder |
| 4.4 Crypto usage (keystore, encryption) | Algorithm + key management review | Coder |
| 4.5 Third-party dependency vulnerability scan | OWASP Dependency-Check report | Coder |
| 4.6 Crash reporting data exposure | PII in logs/crash reports | Coder |

**Acceptance Criteria**: Zero high/critical CVEs, no cleartext, scoped storage compliant, no PII in crashes

---

### Phase 5: Platform Specific (Week 3-4)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 5.1 Android Auto compliance | Car App Library 1.7 RC review | Coder |
| 5.2 Android TV / Leanback compliance | Focus navigation, banner, search | Coder |
| 5.3 Dynamic feature delivery testing | Install-time vs on-demand flows | Coder |
| 5.4 Multi-ABI build verification (arm64, armeabi, x86_64) | APK size + compatibility matrix | Coder |
| 5.5 Fork/build variant differences (mobile/auto/debug/release) | Config drift detection | Coder |

**Acceptance Criteria**: Auto/TV certified, all ABIs build, variant configs documented

---

### Phase 6: Testing & CI/CD (Week 4)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 6.1 Test coverage report (JaCoCo) | Line/branch coverage per module | Coder |
| 6.2 Flaky test identification | Quarantine list + root cause | Coder |
| 6.3 UI test stability (Espresso/Compose) | Pass rate over 50 runs | Coder |
| 6.4 Build reproducibility | Verified reproducible builds | Coder |
| 6.5 Release pipeline audit (signing, versioning) | Checklist + automation gaps | Coder |

**Acceptance Criteria**: Coverage > 70% core, 0 flaky, reproducible builds, automated release

---

### Phase 7: Documentation & Knowledge Transfer (Week 4)
| Task | Deliverable | Owner |
|------|-------------|-------|
| 7.1 Architecture decision records (ADRs) | 5-10 key ADRs | Coder |
| 7.2 Module README template + examples | Standardized docs | Coder |
| 7.3 Onboarding guide (build, run, debug) | Step-by-step + troubleshooting | Coder |
| 7.4 Addon development guide | Sample addon + API docs | Coder |
| 7.5 Known issues / tech debt register | Prioritized backlog | Coder → Lead |

**Acceptance Criteria**: New dev productive in < 2 hours, all modules have README

---

## 4. Quality Gates (Definition of Done)

| Gate | Metric | Threshold |
|------|--------|-----------|
| **Architecture** | Circular dependencies | 0 |
| **Static Analysis** | Critical/High findings | 0 |
| **Complexity** | Avg cyclomatic complexity | < 10 |
| **Coverage** | Core module line coverage | > 70% |
| **Performance** | Cold start (mobile) | < 2s |
| **Memory** | Leaks in 1hr playback | 0 |
| **Security** | High/Critical CVEs | 0 |
| **Build** | Clean build time | < 5 min |
| **Reproducibility** | Bit-for-bit APK | Yes |

---

## 5. Tooling & Automation

```yaml
# Recommended CI additions
static_analysis:
  - spotbugs
  - pmd
  - checkstyle
  - detekt (if Kotlin added)
  - owasp-dependency-check

profiling:
  - leakcanary (debug)
  - android-profiler (automated)
  - perfsetto traces

testing:
  - jacoco (coverage)
  - robolectric (unit)
  - espresso (UI)
  - firebase-test-lab (matrix)

build:
  - gradle-profiler
  - reproducible-builds verification
```

---

## 6. Risk Register (Pre-identified)

| Risk | Likelihood | Impact | Mitigation |
|------|------------|--------|------------|
| Dynamic feature modules increase build complexity | High | Medium | Document module contracts, test isolation |
| VLC engine native libs (ABI, licensing) | Medium | High | Verify GPL compliance, test all ABIs |
| Java-only codebase limits modern Android APIs | Medium | Medium | Evaluate Kotlin migration incrementally |
| Large manifest (800+ lines, 700+ pathPatterns) | High | Low | Generate from data, validate |
| No Kotlin = harder to hire/maintain | Medium | High | ADR on language strategy |
| Xposed dependency for Auto mirroring | Low | High | Document as known constraint |
| Single maintainer (bus factor) | High | Critical | Documentation + onboarding priority |

---

## 7. Deliverables Summary

| # | Artifact | Format | Due |
|---|----------|--------|-----|
| 1 | Architecture Diagram + Module Graph | Mermaid + PNG | Phase 1 |
| 2 | Static Analysis Baseline | HTML + SARIF | Phase 2 |
| 3 | Performance Benchmark Report | Markdown + Charts | Phase 3 |
| 4 | Security Audit Report | PDF + Checklist | Phase 4 |
| 5 | Platform Compliance Matrix | Spreadsheet | Phase 5 |
| 6 | Test Coverage & Flaky Report | HTML + JSON | Phase 6 |
| 7 | ADRs (5-10) | Markdown | Phase 7 |
| 8 | Onboarding Guide | Markdown | Phase 7 |
| 9 | Tech Debt Backlog | GitHub Issues / Jira | Phase 7 |
| 10 | **Final Audit Summary** | **PDF + Presentation** | **Week 4 End** |

---

## 8. Communication Cadence

| Meeting | Frequency | Participants | Purpose |
|---------|-----------|--------------|---------|
| Standup | Daily 15min | Coder + Lead | Blockers, progress |
| Phase Review | End of each phase | Coder + Lead | Gate acceptance |
| Architecture Sync | Weekly 30min | Coder + Lead | Design decisions |
| Final Readout | Once | Coder + Lead + Stakeholders | Summary + priorities |

---

## 9. Escalation Path

```
Coder Agent → Tech Lead (this plan owner) → Engineering Manager → CTO
```

**Immediate escalation triggers**:
- Critical security finding (RCE, data leak)
- Build broken > 4 hours
- License compliance violation
- Data loss risk

---

## 10. Sign-off

| Role | Name | Signature | Date |
|------|------|-----------|------|
| Tech Lead / Architect | [HM-LAP] | | |
| Coder Agent | | | |
| Engineering Manager | | | |

---

*Plan version 1.0 - Created 2026-09-18*
*Review and approve before audit commencement*
# HumanLifeOS — Model-Independent Long-Term Memory & Personal Knowledge System

[English](#english) | [中文说明](#中文说明)

---

<a id="english"></a>
## Overview (English)

**HumanLifeOS** is a full-stack personal knowledge, activity aggregation, and **model-independent long-term memory architecture**. Unlike memory layers tightly coupled to a single LLM vendor, HumanLifeOS separates **primary evidence storage** (documents, activity logs, health/ledger records), **structured semantic understanding** (chunking, association graphs, and human-in-the-loop correction), and **retrieval/MCP interfaces** into an auditable local-first backend.

### System Architecture

```mermaid
flowchart TB
    S["Heterogeneous Sources
Documents · Activity Logs · Manual Captures · Health/Ledger"] --> P["Ingestion & Normalization
(Java 17 + Spring Boot + Python Bridges)"]
    P --> DB["PostgreSQL + Flyway (36 Migrations)
Evidence Store · Memory Items · Understanding Chunks"]
    DB --> U["Record Understanding & Association Engine
Semantic Indexing · Memory Comparison · Correction Feedback"]
    U --> API["REST API + Local MCP Server (`scripts/knowledge_mcp.py`)"]
    API --> UI["Web Workspace (Vue 3 + TypeScript)"]
```

### Core Engineering Highlights

- **Model-Independent Memory Layer (`apps/server/src/main/java/cn/djlife/understanding/`, `knowledge/`)**
  - Decouples raw evidence from derived memory items (`memory_items`, `understanding_chunks`, `understanding_associations`, `association_corrections`, `memory_comparison`).
  - Supports traceable answers (`HistoryAnswerService`, `KnowledgeSemanticIndex`) and human correction loops so model outputs never overwrite ground-truth records.
- **Database Schema Evolution (`apps/server/src/main/resources/db/migration/`)**
  - 36 versioned Flyway SQL migrations covering sources, collections, daily events, activity snapshots, economic ledgers, knowledge archives, and memory comparison.
- **Local Semantic & MCP Tooling (`scripts/`)**
  - Python utilities for local embeddings (`knowledge_embeddings.py`), knowledge archiving (`knowledge_archive.py`), and an MCP bridge (`knowledge_mcp.py`).
- **Automated Verification (`apps/server/src/test/`, `.github/workflows/`)**
  - Backend JUnit tests (e.g., `LocalAccessFilterTest`, `AutomaticMemoryIntegrationTest`, `LongUnderstandingIntegrationTest`) and CI build checks.

### Quick Start

```bash
# 1. Configure environment variables
cp .env.example .env

# 2. Build & test backend (Java 17 + Maven)
cd apps/server
mvn test

# 3. Run frontend (Vue 3 + TypeScript)
cd ../web
npm ci
npm run dev
```

---

<a id="中文说明"></a>
## 中文说明

**HumanLifeOS** 是一个面向多源个人数据治理与**模型无关长期记忆（Model-Independent Long-Term Memory）**的全栈系统，采用 **Java 17 + Spring Boot + PostgreSQL（36 个 Flyway 迁移脚本）+ Vue 3 / TypeScript + Python MCP/向量检索脚本** 构建。

### 核心设计思想

1. **原始证据与衍生记忆解耦**：原始文档、活动轨迹、台账与健康记录独立存证；衍生记忆条目、语义分块（`understanding_chunks`）、关联关系（`understanding_associations`）及人工纠偏记录（`association_corrections`）分层持久化，避免把模型输出直接混为事实依据。
2. **可审计检索与记忆对比**：支持基于历史档案的语义索引、跨版本记忆对比（`memory_comparison`）与可追溯问答，并可通过 `scripts/knowledge_mcp.py` 对接外部 Agent 工具。
3. **工程化交付**：包含完整的后端单元测试、集成测试与 GitHub Actions CI 工作流。

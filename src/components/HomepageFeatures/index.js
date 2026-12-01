import React, {useState} from 'react';
import Link from '@docusaurus/Link';
import styles from './styles.module.css';

const WORKFLOW_STEPS = [
  {
    step: '01',
    title: 'Analyze & Smoke-Probe',
    tagline: 'Score fuzzability and verify auth before sending fuzzing traffic.',
    description:
      'Inspect your OpenAPI contract’s 0–100 Fuzzability Readiness Score and producer-to-consumer resource chains offline, then run a 1-request-per-operation smoke probe to verify connectivity, routing, and credentials.',
    terminalLabel: 'pre-flight · analyze & smoke',
    commands: [
      { bin: 'cats analyze', args: '-c openapi.yml' },
      { bin: 'cats smoke', args: '-c openapi.yml -s http://localhost:8080' },
    ],
    output: [
      { kind: 'heading', text: '=== CATS OpenAPI Fuzzability & Dependency Blueprint ===' },
      { kind: 'kv', label: 'Fuzzability Readiness Score: ', value: '88 / 100 (Grade B)', tone: 'ok' },
      { kind: 'kv', label: 'Execution Order: ', value: 'POST /orders -> GET /orders/{id} -> PATCH -> DELETE', tone: 'muted' },
      { kind: 'spacer' },
      { kind: 'kv', label: 'Smoke Summary: ', value: '24 operations probed | 2XX OK: 24 | 401/403: 0 | 5XX: 0', tone: 'ok' },
    ],
    link: '/docs/getting-started/running-cats',
    linkLabel: 'Pre-flight Checks →',
  },
  {
    step: '02',
    title: 'Fuzz in Execution Waves',
    tagline: 'Run 220+ fuzzers with automatic stateful resource correlation.',
    description:
      'Execute fuzzers across 4 breadth-first waves (seed, coverage, crash, consistency). CATS learns resource IDs and ETags from 2XX responses, feeds them into downstream paths, and defers DELETE teardown until the final wave.',
    terminalLabel: 'wave execution · --profile ci',
    commands: [
      { bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --profile ci' },
      { bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --profile security' },
    ],
    output: [
      { kind: 'kv', label: 'Wave 1/4 [seed]        24 tests   ', value: 'E 0  ·  W 1  ·  S 23', tone: 'ok' },
      { kind: 'kv', label: '  learned pool: ', value: 'orderId=ord_9f2a, ETag="v1" from POST /orders', tone: 'muted' },
      { kind: 'kv', label: 'Wave 2/4 [coverage]   186 tests   ', value: 'E 0  ·  W 4  ·  S 182', tone: 'ok' },
      { kind: 'kv', label: 'Wave 3/4 [crash]      412 tests   ', value: 'E 5  ·  W 2  ·  S 405', tone: 'err' },
      { kind: 'kv', label: 'Wave 4/4 [consistency] 94 tests   ', value: 'E 0  ·  W 0  ·  S 94', tone: 'ok' },
      { kind: 'spacer' },
      { kind: 'kv', label: 'Report: ', value: 'cats-report/index.html  (secrets masked -> replay.env.example)', tone: 'muted' },
    ],
    link: '/docs/getting-started/fuzzer-profiles',
    linkLabel: 'Fuzzer Profiles →',
  },
  {
    step: '03',
    title: 'Declarative Functional Flows',
    tagline: 'Author multi-step CRUD flows and cross-field rules in minimal YAML.',
    description:
      'Combine schema-generated payloads with stateful multi-step workflows, cross-field correlation rules, async polling assertions, and data-driven forEach matrices. You specify only the fields that matter; CATS fills in the rest.',
    terminalLabel: 'flow.yml · cats run',
    commands: [
      { bin: 'cats run', args: 'flow.yml -c openapi.yml -s http://localhost:8080' },
      { bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --correlations rules.yml' },
    ],
    output: [
      { kind: 'code', text: 'steps:' },
      { kind: 'code', text: '  - POST: /orders       # schema-filled payload + overrides' },
      { kind: 'code', text: '    save: { orderId: "id" }' },
      { kind: 'code', text: '    expect: { status: 201 }' },
      { kind: 'code', text: '  - GET: /orders/${orderId}' },
      { kind: 'code', text: '    expect: { status: 200, that: ["body.status == \'OPEN\'"] }' },
      { kind: 'spacer' },
      { kind: 'kv', label: 'Result: ', value: '2/2 flow steps passed in 148ms', tone: 'ok' },
    ],
    link: '/docs/fuzzers/special-fuzzers/functional-fuzzer',
    linkLabel: 'Functional Flows →',
  },
  {
    step: '04',
    title: 'Triage & Verify Fixes Live',
    tagline: 'Group failures by root cause, replay statefully, and prove fixes.',
    description:
      'Collapse hundreds of noisy failures into deduplicated root-cause problems, auto-mine refData.yml and correlations.yml from recorded traffic, replay stateful producer chains, and verify fixes live against your server.',
    terminalLabel: 'triage · live verification',
    commands: [
      { bin: 'cats triage', args: '-r cats-report --verify -s http://localhost:8080' },
      { bin: 'cats replay', args: 'Test42 --stateful --exportFlow flow.yml' },
    ],
    output: [
      { kind: 'heading', text: 'CATS Report Triage: Problems and Evidence' },
      { kind: 'kv', label: 'Saved Tests : ', value: '716  (Errors: 5, Warnings: 7)', tone: 'muted' },
      { kind: 'kv', label: 'Problems    : ', value: '2 on 2 operations  (Grouping Reduction: 83%)', tone: 'muted' },
      { kind: 'spacer' },
      { kind: 'kv', label: '#1 [SERVER_CRASH_5XX] POST /orders       500 -> ', value: 'FIXED (400)', tone: 'ok' },
      { kind: 'kv', label: '#2 [SERVER_CRASH_5XX] PATCH /items/{id}  500 -> ', value: 'STILL_FAILING (500)', tone: 'err' },
    ],
    link: '/docs/getting-started/interpreting-results',
    linkLabel: 'Triage & Replay →',
  },
];

function CopyIcon({copied}) {
  if (copied) {
    return (
      <svg width="13" height="13" viewBox="0 0 16 16" fill="none" aria-hidden="true">
        <path d="M3.5 8.5L6.5 11.5L12.5 4.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    );
  }
  return (
    <svg width="13" height="13" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="5.5" y="5.5" width="8" height="8" rx="1.5" stroke="currentColor" strokeWidth="1.4" />
      <path d="M10.5 5.5V3.5C10.5 2.95 10.05 2.5 9.5 2.5H3.5C2.95 2.5 2.5 2.95 2.5 3.5V9.5C2.5 10.05 2.95 10.5 3.5 10.5H5.5" stroke="currentColor" strokeWidth="1.4" />
    </svg>
  );
}

const CAPABILITIES = [
  {
    title: 'Automatic Resource Correlation',
    body: 'Orders root POST producers ahead of dependent endpoints, learns IDs and ETags from 2XX responses, validates candidates against target schema patterns, and defers DELETE teardown until the final wave.',
    to: '/docs/advanced-topics/runtime-resource-reuse',
  },
  {
    title: 'Deep Schema & Constraint Fuzzing',
    body: 'Tests numeric and string boundaries, exclusiveMinimum/Maximum, multipleOf, minItems/maxItems, minProperties, const/not, ambiguous oneOf branches, type coercion, and Unicode normalization.',
    to: '/docs/fuzzers/field-fuzzers',
  },
  {
    title: 'OWASP API Security Top 10',
    body: 'Detects SQL, NoSQL, LDAP, Command, SSTI, XXE, XSS, SSRF, and Path Traversal injections, BOLA/IDOR, readOnly and undeclared Mass Assignment, HTTP Parameter Pollution, and verb tunneling.',
    to: '/docs/getting-started/fuzzer-profiles',
  },
  {
    title: 'OpenAPI Linting & CI Quality Gates',
    body: (
      <>
        Run 58 contract linters, gate builds with{' '}
        <code className={styles.inlineCode}>--qualityGate</code> and{' '}
        <code className={styles.inlineCode}>--baseline</code> regression diffing,
        export HTML, JUnit, SARIF, HAR, and WFC reports, and keep secrets out of reports with
        automatic masking and <code className={styles.inlineCode}>--mask</code>.
      </>
    ),
    to: '/docs/getting-started/quality-gates',
  },
  {
    title: 'Interactive Terminal UI',
    body: (
      <>
        Follow live wave progress, filter by result reason or response code, inspect
        full request/response payloads, and copy one-click curl reproducers directly
        from your terminal with <code className={styles.inlineCode}>--tui</code>.
      </>
    ),
    to: '/docs/getting-started/tui',
  },
  {
    title: 'Built-In AI Coding Agent Skills',
    body: (
      <>
        Install ready-made CATS skills for Devin, Claude Code, Codex, OpenCode, and
        Cursor with a single command (
        <code className={styles.inlineCode}>cats init --skills</code>) to automate
        API auditing, fuzzing, and test authoring.
      </>
    ),
    to: '/docs/commands-and-arguments/sub-commands',
  },
];

export default function HomepageFeatures() {
  const [activeIndex, setActiveIndex] = useState(0);
  const [copiedId, setCopiedId] = useState(null);

  const activeStep = WORKFLOW_STEPS[activeIndex];

  const handleCopy = (id, fullCommand) => {
    if (typeof navigator !== 'undefined' && navigator.clipboard) {
      navigator.clipboard.writeText(fullCommand).then(() => {
        setCopiedId(id);
        setTimeout(() => setCopiedId((prev) => (prev === id ? null : prev)), 1500);
      });
    }
  };

  return (
    <div className={styles.wrapper}>
      <section className={styles.section}>
        <div className="container">
          <div className={styles.sectionHeader}>
            <div className={styles.eyebrow}>Workflow</div>
            <h2 className={styles.sectionTitle}>From OpenAPI spec to verified fix in four steps.</h2>
            <p className={styles.sectionSubtitle}>
              Every subcommand is designed for both interactive developer workflows and
              machine-readable JSON (<code className={styles.inlineCode}>-j</code>) automation.
            </p>
          </div>

          <div className={styles.workflowStage}>
            <div className={styles.stepRail} role="tablist" aria-label="CATS workflow steps">
              {WORKFLOW_STEPS.map((item, idx) => {
                const isActive = idx === activeIndex;
                return (
                  <button
                    key={item.step}
                    type="button"
                    role="tab"
                    aria-selected={isActive}
                    className={`${styles.railItem} ${isActive ? styles.railItemActive : ''}`}
                    onClick={() => setActiveIndex(idx)}>
                    <div className={styles.railHeader}>
                      <span className={`${styles.stepNumber} ${isActive ? styles.stepNumberActive : ''}`}>
                        {item.step}
                      </span>
                      <span className={styles.railTitle}>{item.title}</span>
                    </div>
                    <p className={styles.railSummary}>
                      {isActive ? item.description : item.tagline}
                    </p>
                    {isActive && (
                      <Link
                        className={styles.railDocLink}
                        to={item.link}
                        onClick={(e) => e.stopPropagation()}>
                        {item.linkLabel}
                      </Link>
                    )}
                  </button>
                );
              })}
            </div>

            <div className={styles.stagePanel} role="tabpanel" aria-label={activeStep.title}>
              <div className={styles.stageHeader}>
                <div className={styles.stageTitleGroup}>
                  <span className={styles.stageStepPill}>Step {activeStep.step}</span>
                  <span className={styles.stageLabel}>{activeStep.terminalLabel}</span>
                </div>
                <div className={styles.stageNav}>
                  <button
                    type="button"
                    className={styles.stageNavBtn}
                    disabled={activeIndex === 0}
                    onClick={() => setActiveIndex((i) => Math.max(0, i - 1))}
                    aria-label="Previous step">
                    ←
                  </button>
                  <span className={styles.stageCounter}>
                    {activeIndex + 1} / {WORKFLOW_STEPS.length}
                  </span>
                  <button
                    type="button"
                    className={styles.stageNavBtn}
                    disabled={activeIndex === WORKFLOW_STEPS.length - 1}
                    onClick={() => setActiveIndex((i) => Math.min(WORKFLOW_STEPS.length - 1, i + 1))}
                    aria-label="Next step">
                    →
                  </button>
                </div>
              </div>

              <div className={styles.stageCommands}>
                {activeStep.commands.map((cmd, idx) => {
                  const full = `${cmd.bin} ${cmd.args}`;
                  const cmdId = `${activeStep.step}-${idx}`;
                  const isCopied = copiedId === cmdId;
                  return (
                    <div key={cmdId} className={styles.cmdRow}>
                      <code className={styles.cmdText}>
                        <span className={styles.cmdPrompt} aria-hidden="true">$</span>
                        <span className={styles.cmdBin}>{cmd.bin}</span>{' '}
                        <span className={styles.cmdArgs}>{cmd.args}</span>
                      </code>
                      <button
                        type="button"
                        className={`${styles.cmdCopy} ${isCopied ? styles.cmdCopyDone : ''}`}
                        onClick={() => handleCopy(cmdId, full)}
                        aria-label={`Copy command: ${full}`}
                        title={isCopied ? 'Copied' : 'Copy command'}>
                        <CopyIcon copied={isCopied} />
                      </button>
                    </div>
                  );
                })}
              </div>

              <div className={styles.stageOutput}>
                {activeStep.output.map((line, idx) => {
                  if (line.kind === 'spacer') {
                    return <div key={idx} className={styles.outSpacer} />;
                  }
                  if (line.kind === 'heading') {
                    return <div key={idx} className={styles.outHeading}>{line.text}</div>;
                  }
                  if (line.kind === 'code') {
                    return <div key={idx} className={styles.outCode}>{line.text}</div>;
                  }
                  return (
                    <div key={idx} className={styles.outLine}>
                      <span className={styles.outLabel}>{line.label}</span>
                      <span
                        className={
                          line.tone === 'ok'
                            ? styles.outOk
                            : line.tone === 'err'
                              ? styles.outErr
                              : styles.outMuted
                        }>
                        {line.value}
                      </span>
                    </div>
                  );
                })}
              </div>
            </div>
          </div>
        </div>
      </section>

      <section className={styles.sectionAlt}>
        <div className="container">
          <div className={styles.sectionHeader}>
            <div className={styles.eyebrow}>Architecture</div>
            <h2 className={styles.sectionTitle}>Engineered for real-world APIs.</h2>
            <p className={styles.sectionSubtitle}>
              Compiled to a standalone GraalVM native binary with deterministic seeding, multi-content-type negotiation, and zero external runtime dependencies.
            </p>
          </div>

          <div className={styles.bentoGrid}>
            {CAPABILITIES.map((cap) => (
              <Link key={cap.title} to={cap.to} className={styles.bentoCard}>
                <h3 className={styles.bentoTitle}>{cap.title}</h3>
                <p className={styles.bentoBody}>{cap.body}</p>
              </Link>
            ))}
          </div>
        </div>
      </section>
    </div>
  );
}

import React, {useState} from 'react';
import Link from '@docusaurus/Link';
import styles from './styles.module.css';

const WORKFLOW_STEPS = [
  {
    step: '1',
    title: 'Analyze and smoke-probe',
    tagline: 'Check contract readiness and auth before sending fuzzing traffic.',
    description:
      'Score contract fuzzability offline, inspect producer-to-consumer resource chains, and send one request per operation to verify routing and credentials.',
    commands: [
      {bin: 'cats analyze', args: '-c openapi.yml --mermaid'},
      {bin: 'cats smoke', args: '-c openapi.yml -s http://localhost:8080'},
    ],
    renderOutput: () => (
      <>
        <div className={styles.outLine}>
          <span className={styles.ansiBoldCyan}>CATS</span>
          <span className={styles.ansiBold}> Analyze</span>
          <span className={styles.ansiDim}> · openapi.yml</span>
        </div>
        <div className={styles.outLine}>
          {'  '}
          <span className={styles.ansiBadgeGreen}>B</span>
          {'  '}
          <span className={styles.ansiBoldGreen}>88</span>
          <span className={styles.ansiDim}>/100</span>
          {'  '}
          <span className={styles.ansiGreen}>━━━━━━━━━━━━━━━━━━━━</span>
          <span className={styles.ansiDim}>───</span>
        </div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiBoldCyan}>▌</span>
          <span className={styles.ansiBold}>Dependency tree</span>
        </div>
        <div className={styles.outLine}>
          {'  '}
          <span className={styles.ansiGreen}>POST</span> /orders{' '}
          <span className={styles.ansiDim}>(produces {'{id}'})</span>
        </div>
        <div className={styles.outLine}>
          {'    '}
          <span className={styles.ansiDim}>└── </span>
          <span className={styles.ansiBlue}>GET</span>/<span className={styles.ansiMagenta}>PATCH</span>/<span className={styles.ansiRed}>DELETE</span> /orders/
          <span className={styles.ansiDim}>{'{'}</span>
          <span className={styles.ansiCyan}>id</span>
          <span className={styles.ansiDim}>{'}'}</span>
        </div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiBoldCyan}>▌</span>
          <span className={styles.ansiBold}>Smoke check</span>
        </div>
        <div className={styles.outLine}>
          24 operations<span className={styles.ansiDim}> · </span>
          <span className={styles.ansiGreen}>✔ 24 ok</span>{'  '}
          <span className={styles.ansiBadgeGreen}>READY</span>
        </div>
      </>
    ),
    link: '/docs/getting-started/running-cats',
    linkLabel: 'Pre-flight checks →',
  },
  {
    step: '2',
    title: 'Fuzz in execution waves',
    tagline: 'Run 226 fuzzers with automatic resource correlation.',
    description:
      'Execute fuzzers across four breadth-first waves (Seed, Coverage, Crash, Full) plus optional Wave 5 undocumented-path inference. CATS reuses IDs and ETags from 2XX responses, learns volatile fields passively, and defers DELETE and session-disrupting operations.',
    commands: [
      {bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --profile ci'},
      {bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --changedSince git:main:openapi.yml --reportFormat HTML_JS,SARIF,HAR'},
    ],
    renderOutput: () => (
      <>
        <div className={styles.outLine}>
          <span className={styles.ansiGreen}>━━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>1/4</span> <span className={styles.ansiBold}>Seed    </span>{'   '}3 paths{'  '} 312ms{'  '}
          <span className={styles.ansiDim}>✖ 0   </span> <span className={styles.ansiDim}>⚠ 0   </span> <span className={styles.ansiGreen}>✔ 24  </span>{'  '}
          <span className={styles.ansiGreen}>✔</span>
        </div>
        <div className={styles.outLine}>
          <span className={styles.ansiYellow}>━</span><span className={styles.ansiGreen}>━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>2/4</span> <span className={styles.ansiBold}>Coverage</span>{'   '}3 paths{'  '} 890ms{'  '}
          <span className={styles.ansiDim}>✖ 0   </span> <span className={styles.ansiBoldYellow}>⚠ 4   </span> <span className={styles.ansiGreen}>✔ 182 </span>{'  '}
          <span className={styles.ansiDim}>✔</span>
        </div>
        <div className={styles.outLine}>
          <span className={styles.ansiRed}>━</span><span className={styles.ansiYellow}>━</span><span className={styles.ansiGreen}>━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>3/4</span> <span className={styles.ansiBold}>Crash   </span>{'   '}3 paths{'  '}  3.4s{'  '}
          <span className={styles.ansiBoldRed}>✖ 5   </span> <span className={styles.ansiBoldYellow}>⚠ 2   </span> <span className={styles.ansiGreen}>✔ 405 </span>{'  '}
          <span className={styles.ansiDim}>✔</span>
        </div>
        <div className={styles.outLine}>
          <span className={styles.ansiGreen}>━━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>4/4</span> <span className={styles.ansiBold}>Full    </span>{'   '}3 paths{'  '}  1.8s{'  '}
          <span className={styles.ansiDim}>✖ 0   </span> <span className={styles.ansiDim}>⚠ 0   </span> <span className={styles.ansiGreen}>✔ 94  </span>{'  '}
          <span className={styles.ansiGreen}>✔</span>
        </div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiDim}>Report</span>{'  '}
          <span className={styles.ansiLink}>cats-report/index.html</span>{' '}
          <span className={styles.ansiDim}>↗ · sarif · har (secrets masked)</span>
        </div>
      </>
    ),
    link: '/docs/getting-started/fuzzer-profiles',
    linkLabel: 'Fuzzer profiles →',
  },
  {
    step: '3',
    title: 'Run declarative functional flows',
    tagline: 'Write multi-step CRUD flows and custom security checks in YAML.',
    description:
      'Combine schema-generated payloads with multi-step workflows, built-in #(...) helpers for dates, UUIDs, and random values, cross-field correlation rules, async polling, and custom security payloads.',
    commands: [
      {bin: 'cats run', args: 'flow.yml -c openapi.yml -s http://localhost:8080'},
      {bin: 'cats', args: '-c openapi.yml -s http://localhost:8080 --correlations rules.yml'},
    ],
    renderOutput: () => (
      <>
        <div className={styles.outCode}>steps:</div>
        <div className={styles.outCode}>  - POST: /orders</div>
        <div className={styles.outCode}>    body: {'{ code: "ORD-#(upper(alpha(4)))", expires: "#(todayPlus(30))" }'}</div>
        <div className={styles.outCode}>    save: {'{ orderId: "id" }'}</div>
        <div className={styles.outCode}>    expect: {'{ status: 201 }'}</div>
        <div className={styles.outCode}>  - GET: /orders/${'{orderId}'}</div>
        <div className={styles.outCode}>    expect: {'{ status: 200, that: ["body.status == \'OPEN\'"] }'}</div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiBadgeGreen}>PASS</span>{'  '}
          <span className={styles.ansiBold}>Quality gate passed</span>
          <span className={styles.ansiDim}> · 2/2 flow steps in 148ms</span>
        </div>
      </>
    ),
    link: '/docs/fuzzers/special-fuzzers/functional-fuzzer',
    linkLabel: 'Functional flows →',
  },
  {
    step: '4',
    title: 'Triage, compare baselines, and verify fixes',
    tagline: 'Group failures by root cause and verify fixes against the live server.',
    description:
      'Collapse noisy failures into deduplicated problems, export refData.yml, correlations.yml, and OpenAPI Overlay 1.0 patches, diff baselines in CI as JSON or Markdown, and replay representative requests to confirm fixes.',
    commands: [
      {bin: 'cats triage', args: '-r cats-report -c openapi.yml --verify -s http://localhost:8080'},
      {bin: 'cats compare', args: '--baseline main-report --target pr-report --markdown'},
    ],
    renderOutput: () => (
      <>
        <div className={styles.outLine}>
          <span className={styles.ansiBoldCyan}>CATS</span>
          <span className={styles.ansiBold}> Triage</span>
          <span className={styles.ansiDim}> · cats-report</span>
        </div>
        <div className={styles.outLine}>
          <span className={styles.ansiBold}>716</span> tests<span className={styles.ansiDim}> · </span>
          <span className={styles.ansiBoldRed}>5 errors</span><span className={styles.ansiDim}> · </span>
          <span className={styles.ansiBoldYellow}>7 warnings</span><span className={styles.ansiDim}> · </span>
          <span className={styles.ansiBold}>2 problems</span>{' '}
          <span className={styles.ansiDim}>(89% reduction)</span>
        </div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiBadgeRed}> 1</span>{' '}
          <span className={styles.ansiBold}>Server error (HTTP <span className={styles.ansiBoldRed}>500</span>): BigDecimal overflow</span>{'  '}
          <span className={styles.ansiDim}>4a81c0ef</span>
        </div>
        <div className={styles.outLine}>
          {'    '}<span className={styles.ansiDim}>│</span>{' '}
          <span className={styles.ansiRed}>[SERVER_CRASH_5XX]</span>{' '}
          <span className={styles.ansiGreen}>POST</span> /orders <span className={styles.ansiDim}>→</span> HTTP <span className={styles.ansiBoldRed}>500</span>{' '}
          <span className={styles.ansiGreen}>[FIXED → HTTP 400]</span>
        </div>
        <div className={styles.outSpacer} />
        <div className={styles.outLine}>
          <span className={styles.ansiBadgeRed}> 2</span>{' '}
          <span className={styles.ansiBold}>Server error (HTTP <span className={styles.ansiBoldRed}>500</span>): NullPointerException</span>{'  '}
          <span className={styles.ansiDim}>9c21d4b8</span>
        </div>
        <div className={styles.outLine}>
          {'    '}<span className={styles.ansiDim}>│</span>{' '}
          <span className={styles.ansiRed}>[SERVER_CRASH_5XX]</span>{' '}
          <span className={styles.ansiMagenta}>PATCH</span> /items/<span className={styles.ansiDim}>{'{'}</span><span className={styles.ansiCyan}>id</span><span className={styles.ansiDim}>{'}'}</span> <span className={styles.ansiDim}>→</span> HTTP <span className={styles.ansiBoldRed}>500</span>{' '}
          <span className={styles.ansiRed}>[STILL FAILING → HTTP 500]</span>
        </div>
      </>
    ),
    link: '/docs/getting-started/interpreting-results',
    linkLabel: 'Triage & replay →',
  },
];

const CAPABILITIES = [
  {
    title: 'Stateful resource correlation',
    body: 'Preseeds collection GETs, orders POST producers ahead of dependent endpoints, reuses live IDs and ETags across requests, and defers DELETE and session-disrupting operations until the end.',
    meta: 'POST /orders -> GET / PATCH / DELETE /orders/{id}',
    to: '/docs/advanced-topics/runtime-resource-reuse',
  },
  {
    title: 'OpenAPI 2.0, 3.0, and 3.1 fuzzing & linting',
    body: 'Tests numeric and string bounds, exclusiveMinimum/Maximum, multipleOf, minItems/maxItems, const/not, allOf/oneOf/anyOf composition, type coercion, Unicode edge cases, and OpenAPI Overlay 1.0/1.1 patches.',
    meta: '226 fuzzers · 68 linters · 13 portfolio linters · custom --rules · 108 format generators',
    to: '/docs/fuzzers/field-fuzzers',
  },
  {
    title: 'OWASP API security & access-policy checks',
    body: 'Probes SQL, NoSQL, LDAP, Command, SSTI, XXE, XSS, SSRF, and Path Traversal injections, BOLA/IDOR, Mass Assignment, path-normalization and HEAD ACL bypasses, multi-identity access-policy oracles, and optional Wave 5 shadow-path discovery.',
    meta: '--profile security · --wfcAuthUsers',
    to: '/docs/getting-started/fuzzer-profiles',
  },
  {
    title: 'CI quality gates & PR diffing',
    body: 'Scope PR runs with --changedSince, gate builds with --qualityGate and --baseline, and export HTML, JUnit XML, SARIF 2.1.0, HAR 1.2, OpenAPI Overlay 1.0, WFC reports, and Markdown diffs with automatic secret masking.',
    meta: '--changedSince · --baseline · --reportFormat',
    to: '/docs/getting-started/quality-gates',
  },
  {
    title: 'Project configuration in cats.yml',
    body: 'Keep contract, overlays, server, headers, reference data, correlations, custom profiles, and quality gates in one auto-discovered YAML file with JSON Schema autocomplete.',
    meta: 'cats init -c openapi.yml && cats',
    to: '/docs/getting-started/project-config',
  },
  {
    title: 'Interactive TUI, scripting & AI agent skills',
    body: 'Monitor and inspect requests live in the terminal with --tui, pipe structured -j JSON straight to jq, or install bundled CATS skills for Devin, Claude Code, Codex, Cursor, and OpenCode.',
    meta: '--tui · -j · cats init --skills',
    to: '/docs/getting-started/tui',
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
      <section className={styles.sectionSubtle}>
        <div className="container">
          <div className={styles.sectionInner}>
            <div className={styles.sectionHeader}>
              <h2 className={styles.sectionTitle}>How a run works</h2>
              <p className={styles.sectionSubtitle}>
                Inspect your contract offline, run breadth-first fuzzing waves, execute stateful
                flows, and verify fixes against the live API.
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
                        <span className={styles.stepNumber}>{item.step}.</span>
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
                  {activeStep.renderOutput()}
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>

      <section className={styles.section}>
        <div className="container">
          <div className={styles.sectionInner}>
            <div className={styles.sectionHeader}>
              <h2 className={styles.sectionTitle}>What CATS covers</h2>
              <p className={styles.sectionSubtitle}>
                Deterministic contract fuzzing, security checks, and CI reporting with no runtime
                dependencies.
              </p>
            </div>

            <div className={styles.capList}>
              {CAPABILITIES.map((cap) => (
                <div key={cap.title} className={styles.capItem}>
                  <h3 className={styles.capTitle}>
                    <Link to={cap.to}>{cap.title}</Link>
                  </h3>
                  <p className={styles.capBody}>{cap.body}</p>
                  <code className={styles.capMeta}>{cap.meta}</code>
                </div>
              ))}
            </div>
          </div>
        </div>
      </section>

      <section className={styles.closingSection}>
        <div className="container">
          <div className={styles.closingInner}>
            <span className={styles.closingNote}>
              Apache 2.0 open source · Standalone native binaries for macOS &amp; Linux, plus Uber-JAR (Java 25+)
            </span>
            <div className={styles.closingLinks}>
              <Link to="/docs/intro">Quick Start</Link>
              <Link to="/docs/getting-started/project-config">cats.yml Reference</Link>
              <Link to="/docs/commands-and-arguments/arguments">CLI Arguments</Link>
              <Link to="/docs/upgrading-to-16">Upgrading to 16.0</Link>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}

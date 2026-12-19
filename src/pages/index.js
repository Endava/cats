import React, {useState} from 'react';
import Link from '@docusaurus/Link';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import Layout from '@theme/Layout';
import HomepageFeatures from '@site/src/components/HomepageFeatures';

import styles from './index.module.css';

const INSTALL_CMD = 'brew tap endava/tap && brew install cats';

const TUI_FUZZERS = [
  {name: 'ExtremeNegativeDecimals', tests: 48, success: 46, warns: 0, errors: 2, skipped: 0, avg: '19ms'},
  {name: 'ReadOnlyFieldsMassAssignment', tests: 34, success: 33, warns: 0, errors: 1, skipped: 0, avg: '14ms'},
  {name: 'PaginationLimitHonored', tests: 18, success: 15, warns: 3, errors: 0, skipped: 0, avg: '22ms'},
  {name: 'HappyPath', tests: 24, success: 24, warns: 0, errors: 0, skipped: 0, avg: '11ms'},
];

function CopyIcon({copied}) {
  if (copied) {
    return (
      <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
        <path d="M3.5 8.5L6.5 11.5L12.5 4.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
    );
  }
  return (
    <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <rect x="5.5" y="5.5" width="8" height="8" rx="1.5" stroke="currentColor" strokeWidth="1.4" />
      <path d="M10.5 5.5V3.5C10.5 2.95 10.05 2.5 9.5 2.5H3.5C2.95 2.5 2.5 2.95 2.5 3.5V9.5C2.5 10.05 2.95 10.5 3.5 10.5H5.5" stroke="currentColor" strokeWidth="1.4" />
    </svg>
  );
}

function CliPreview() {
  return (
    <div className={styles.terminalCanvas}>
      <div className={styles.cmdBar}>
        <span className={styles.ansiGreen}>$</span>{' '}
        <span className={styles.ansiWhite}>cats -c openapi.yml -s https://staging.api.dev --profile ci</span>
      </div>
      <pre className={styles.cliPre}>
        <code>
          <span className={styles.ansiBoldCyan}>CATS</span>{' '}
          <span className={styles.ansiDim}>16.0.0 ·</span>{' '}
          <span className={styles.ansiWhite}>https://staging.api.dev</span>{' '}
          <span className={styles.ansiDim}>(openapi.yml)</span>
          {'\n'}
          <span className={styles.ansiBold}>3</span> paths{' '}
          <span className={styles.ansiDim}>·</span>{' '}
          <span className={styles.ansiBold}>8</span> operations{' '}
          <span className={styles.ansiDim}>·</span>{' '}
          <span className={styles.ansiBold}>92</span> fuzzers{' '}
          <span className={styles.ansiDim}>·</span>{' '}
          profile <span className={styles.ansiCyan}>ci</span>{' '}
          <span className={styles.ansiDim}>· seed 0</span>
          {'\n\n'}
          <span className={styles.ansiGreen}>━━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>1/4</span>{' '}
          <span className={styles.ansiBold}>Seed    </span>{'     '}
          <span className={styles.ansiWhite}>3 paths</span>{'   '}
          <span className={styles.ansiWhite}> 312ms</span>{'  '}
          <span className={styles.ansiDim}>✖ 0     </span>{' '}
          <span className={styles.ansiDim}>⚠ 0    </span>{' '}
          <span className={styles.ansiGreen}>✔ 12    </span>{'  '}
          <span className={styles.ansiGreen}>✔</span>
          {'\n'}
          <span className={styles.ansiYellow}>━</span><span className={styles.ansiGreen}>━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>2/4</span>{' '}
          <span className={styles.ansiBold}>Coverage</span>{'     '}
          <span className={styles.ansiWhite}>3 paths</span>{'   '}
          <span className={styles.ansiWhite}> 890ms</span>{'  '}
          <span className={styles.ansiDim}>✖ 0     </span>{' '}
          <span className={styles.ansiBoldYellow}>⚠ 1    </span>{' '}
          <span className={styles.ansiGreen}>✔ 84    </span>{'  '}
          <span className={styles.ansiDim}>✔</span>
          {'\n'}
          <span className={styles.ansiRed}>━</span><span className={styles.ansiYellow}>━</span><span className={styles.ansiGreen}>━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>3/4</span>{' '}
          <span className={styles.ansiBold}>Crash   </span>{'     '}
          <span className={styles.ansiWhite}>3 paths</span>{'   '}
          <span className={styles.ansiWhite}>  3.4s</span>{'  '}
          <span className={styles.ansiBoldRed}>✖ 3     </span>{' '}
          <span className={styles.ansiBoldYellow}>⚠ 2    </span>{' '}
          <span className={styles.ansiGreen}>✔ 241   </span>{'  '}
          <span className={styles.ansiDim}>✔</span>
          {'\n'}
          <span className={styles.ansiGreen}>━━━━━━━━</span>{'  '}
          <span className={styles.ansiDim}>4/4</span>{' '}
          <span className={styles.ansiBold}>Full    </span>{'     '}
          <span className={styles.ansiWhite}>3 paths</span>{'   '}
          <span className={styles.ansiWhite}>  1.8s</span>{'  '}
          <span className={styles.ansiDim}>✖ 0     </span>{' '}
          <span className={styles.ansiDim}>⚠ 0    </span>{' '}
          <span className={styles.ansiGreen}>✔ 85    </span>{'  '}
          <span className={styles.ansiGreen}>✔</span>
          {'\n\n'}
          <span className={styles.ansiBoldCyan}>▌</span><span className={styles.ansiBold}>Errors by reason</span>
          {'\n'}
          {'  '}<span className={styles.ansiBold}>2</span>{'  '}<span className={styles.ansiRed}>━━━━━━━━━━━━━━</span>{'  '}Unexpected behaviour <span className={styles.ansiBoldRed}>500</span>
          {'\n'}
          {'  '}<span className={styles.ansiBold}>1</span>{'  '}<span className={styles.ansiRed}>━━━━━━━</span>{'         '}Mass Assignment vulnerability detected
          {'\n\n'}
          <span className={styles.ansiWhite}>Finished in 6.4s</span>{' '}
          <span className={styles.ansiDim}>·</span>{' '}
          <span className={styles.ansiWhite}>428 tests reported</span>{' '}
          <span className={styles.ansiDim}>·</span>{' '}
          <span className={styles.ansiWhite}>428 requests sent</span>
          {'\n'}
          <span className={styles.ansiRed}>━</span><span className={styles.ansiYellow}>━</span><span className={styles.ansiGreen}>━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━</span>
          {'\n'}
          <span className={styles.ansiBoldRed}>✖ 3 errors</span>
          <span className={styles.ansiDim}>  ·  </span>
          <span className={styles.ansiBoldYellow}>⚠ 3 warnings</span>
          <span className={styles.ansiDim}>  ·  </span>
          <span className={styles.ansiGreen}>✔ 422 passed</span>
          {'\n'}
          <span className={styles.ansiWhite}>Distinct problems: </span>
          <span className={styles.ansiBoldRed}>3</span>
          <span className={styles.ansiDim}> (</span>
          <span className={styles.ansiBoldRed}>1 server crash</span>
          <span className={styles.ansiDim}>)</span>
          {'\n'}
          {'  '}<span className={styles.ansiRed}>✖</span>{'  '}<span className={styles.ansiBold}>2</span>{'  '}Server error (HTTP <span className={styles.ansiBoldRed}>500</span>): BigDecimal overflow{'  '}<span className={styles.ansiGreen}>POST</span> /orders
          {'\n'}
          {'  '}<span className={styles.ansiRed}>✖</span>{'  '}<span className={styles.ansiBold}>1</span>{'  '}Mass Assignment vulnerability detected{'  '}<span className={styles.ansiMagenta}>PATCH</span> /orders/<span className={styles.ansiDim}>{'{'}</span><span className={styles.ansiCyan}>id</span><span className={styles.ansiDim}>{'}'}</span>
          {'\n'}
          {'  '}<span className={styles.ansiYellow}>⚠</span>{'  '}<span className={styles.ansiBold}>3</span>{'  '}Pagination limit ignored{'  '}<span className={styles.ansiBlue}>GET</span> /orders
          {'\n\n'}
          <span className={styles.ansiBadgeRed}>FAIL</span>{'  '}
          <span className={styles.ansiBold}>Quality gate failed</span>
          <span className={styles.ansiDim}> · Default: fail on any error</span>
          {'\n'}
          <span className={styles.ansiDim}>Report</span>{'  '}
          <span className={styles.ansiLink}>cats-report/index.html</span>{' '}
          <span className={styles.ansiDim}>↗</span>
        </code>
      </pre>
    </div>
  );
}

function TuiPreview() {
  const [selectedRow, setSelectedRow] = useState(0);

  return (
    <div className={styles.terminalCanvas}>
      <div className={styles.cmdBar}>
        <span className={styles.ansiGreen}>$</span>{' '}
        <span className={styles.ansiWhite}>cats -c openapi.yml -s https://staging.api.dev --profile ci --tui</span>
      </div>
      <div className={styles.tuiCanvas}>
        <div className={styles.tuiBoxCyan}>
          <span className={styles.tuiTitleCyan}>
            CATS REST API Fuzzer  •  Finished  •  00:00:06  •  428 tests reported
          </span>
        </div>

        <div className={styles.tuiBox}>
          <span className={styles.tuiLegend}>Paths</span>
          <div className={styles.tuiProgressLine}>
            <span className={styles.ansiWhite}>3 / 3 paths • Wave 4/4 (Full)</span>
            <span className={styles.tuiGauge} aria-hidden="true">
              ━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━
            </span>
          </div>
        </div>

        <div className={styles.tuiBox}>
          <span className={styles.tuiLegend}>Run configuration</span>
          <div className={styles.tuiConfigGrid}>
            <div><span className={styles.ansiBlue}>OpenAPI specs:</span> openapi.yml</div>
            <div><span className={styles.ansiBlue}>API base url:</span> https://staging.api.dev</div>
            <div>
              <span className={styles.ansiBlue}>Configured:</span> 3/3 paths • 92/226 fuzzers • HTTP methods: POST, GET, PATCH, DELETE, OPTIONS
            </div>
            <div className={styles.tuiCounts}>
              <span className={styles.ansiGreen}>Success: 422</span>
              <span className={styles.ansiYellow}>Warnings: 3</span>
              <span className={styles.ansiRed}>Errors: 3</span>
              <span className={styles.ansiMagenta}>Not reported: 0</span>
              <span className={styles.ansiCyan}>Throttled: 0</span>
            </div>
          </div>
        </div>

        <div className={styles.tuiBox}>
          <span className={styles.tuiLegend}>Fuzzers run • 1-4 of 92 • Enter shows retained tests</span>
          <div className={styles.tuiTable}>
            <div className={styles.tuiTableHead}>
              <span>Fuzzer</span>
              <span>Tests</span>
              <span>Success</span>
              <span>Warnings</span>
              <span>Errors</span>
              <span>Skipped</span>
              <span>Avg Time</span>
            </div>
            {TUI_FUZZERS.map((row, idx) => (
              <button
                key={row.name}
                type="button"
                className={`${styles.tuiTableRow} ${selectedRow === idx ? styles.tuiTableRowActive : ''}`}
                onClick={() => setSelectedRow(idx)}>
                <span className={styles.tuiFuzzerName}>
                  {selectedRow === idx ? '› ' : '  '}{row.name}
                </span>
                <span>{row.tests}</span>
                <span className={styles.ansiGreen}>{row.success}</span>
                <span className={row.warns > 0 ? styles.ansiYellow : ''}>{row.warns}</span>
                <span className={row.errors > 0 ? styles.ansiRed : ''}>{row.errors}</span>
                <span>{row.skipped}</span>
                <span className={styles.ansiDim}>{row.avg}</span>
              </button>
            ))}
          </div>
        </div>

        <div className={styles.tuiFooter}>
          <span><b className={styles.ansiCyan}>1</b> overview</span>
          <span><b className={styles.ansiCyan}>2</b> tests</span>
          <span><b className={styles.ansiCyan}>3</b> summary</span>
          <span><b className={styles.ansiCyan}>4</b> reasons</span>
          <span><b className={styles.ansiCyan}>5</b> paths</span>
          <span><b className={styles.ansiCyan}>6</b> timings</span>
          <span><b className={styles.ansiCyan}>?</b> help</span>
          <span><b className={styles.ansiCyan}>q</b> quit</span>
        </div>
      </div>
    </div>
  );
}

function HtmlReportPreview() {
  const [reportTab, setReportTab] = useState('problems');

  return (
    <div className={styles.reportShell}>
      <div className={styles.reportBanner}>
        <span>Generated with CATS 16.0.0 on macOS</span>
        <span className={styles.reportBannerTime}>cats-report/index.html</span>
      </div>

      <div className={styles.reportHeader}>
        <span className={styles.reportBrand}>CATS Report</span>
        <div className={styles.reportViewToggle} role="tablist" aria-label="HTML report view">
          <button
            type="button"
            role="tab"
            aria-selected={reportTab === 'problems'}
            className={`${styles.reportViewBtn} ${reportTab === 'problems' ? styles.reportViewBtnActive : ''}`}
            onClick={() => setReportTab('problems')}>
            Problems (3)
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={reportTab === 'all'}
            className={`${styles.reportViewBtn} ${reportTab === 'all' ? styles.reportViewBtnActive : ''}`}
            onClick={() => setReportTab('all')}>
            All tests (428)
          </button>
        </div>
      </div>

      <div className={styles.reportBody}>
        <div className={styles.reportOverviewRow}>
          <div className={styles.reportSection}>
            <div className={styles.reportSectionTitle}>Tests reported</div>
            <div className={styles.reportBigNum}>428 tests</div>
            <div className={styles.reportDonutRow}>
              <svg width="78" height="78" viewBox="0 0 36 36" className={styles.donutSvg} aria-hidden="true">
                <circle cx="18" cy="18" r="14" fill="none" stroke="#16a34a" strokeWidth="4.2" strokeDasharray="86 2" strokeDashoffset="0" />
                <circle cx="18" cy="18" r="14" fill="none" stroke="#f5a505" strokeWidth="4.2" strokeDasharray="1.5 86.5" strokeDashoffset="-86" />
                <circle cx="18" cy="18" r="14" fill="none" stroke="#d20011" strokeWidth="4.2" strokeDasharray="1.5 86.5" strokeDashoffset="-87.5" />
              </svg>
              <div className={styles.reportLegend}>
                <div><span className={styles.legendDotOk} /> Success <b>422</b></div>
                <div><span className={styles.legendDotWarn} /> Warnings <b>3</b></div>
                <div><span className={styles.legendDotErr} /> Errors <b>3</b></div>
              </div>
            </div>
          </div>

          <div className={styles.reportSection}>
            <div className={styles.reportSectionTitle}>Run health &amp; diagnostics</div>
            <div className={styles.reportDiagRows}>
              <div className={styles.reportDiagRow}>
                <span>Run outcome</span>
                <span className={styles.pillSuccess}>COMPLETED</span>
              </div>
              <div className={styles.reportDiagRow}>
                <span>Quality gate <small>(failOn=error)</small></span>
                <span className={styles.pillError}>FAILED</span>
              </div>
              <div className={styles.reportDiagRow}>
                <span>Execution time / Avg response</span>
                <b>6.42s · 16ms</b>
              </div>
              <div className={styles.reportDiagRow}>
                <span>Fuzzers / Paths in scope <small>(profile: ci)</small></span>
                <b>92/226 fuzzers · 3/3 paths</b>
              </div>
            </div>
          </div>
        </div>

        {reportTab === 'problems' ? (
          <div className={styles.reportList}>
            <div className={styles.reportProblemRow}>
              <span className={styles.pillError}>ERROR</span>
              <span className={styles.httpMethodPost}>POST</span>
              <span className={styles.reportPath}>/orders</span>
              <span className={styles.reportReason}>Unexpected response code: 500 (BigDecimal overflow)</span>
              <span className={styles.reportMeta}>2 tests · 4a81c0ef</span>
            </div>
            <div className={styles.reportProblemRow}>
              <span className={styles.pillError}>ERROR</span>
              <span className={styles.httpMethodPatch}>PATCH</span>
              <span className={styles.reportPath}>/orders/{'{id}'}</span>
              <span className={styles.reportReason}>Mass Assignment vulnerability detected (approvedBy)</span>
              <span className={styles.reportMeta}>1 test · 9c21d4b8</span>
            </div>
            <div className={styles.reportProblemRow}>
              <span className={styles.pillWarn}>WARN</span>
              <span className={styles.httpMethodGet}>GET</span>
              <span className={styles.reportPath}>/orders</span>
              <span className={styles.reportReason}>Pagination limit ignored (returned 14 items for limit=1)</span>
              <span className={styles.reportMeta}>3 tests · 7f10a39c</span>
            </div>
          </div>
        ) : (
          <div className={styles.reportList}>
            <div className={styles.reportProblemRow}>
              <span className={styles.reportTestId}>Test 214</span>
              <span className={styles.httpMethodPost}>POST</span>
              <span className={styles.reportPath}>/orders</span>
              <span className={styles.reportReason}>ExtremeNegativeDecimals · HTTP 500</span>
              <span className={styles.pillError}>ERROR</span>
            </div>
            <div className={styles.reportProblemRow}>
              <span className={styles.reportTestId}>Test 391</span>
              <span className={styles.httpMethodPatch}>PATCH</span>
              <span className={styles.reportPath}>/orders/{'{id}'}</span>
              <span className={styles.reportReason}>ReadOnlyFieldsMassAssignment · HTTP 200</span>
              <span className={styles.pillError}>ERROR</span>
            </div>
            <div className={styles.reportProblemRow}>
              <span className={styles.reportTestId}>Test 1</span>
              <span className={styles.httpMethodPost}>POST</span>
              <span className={styles.reportPath}>/orders</span>
              <span className={styles.reportReason}>HappyPath · HTTP 201</span>
              <span className={styles.pillSuccess}>SUCCESS</span>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

function HomepageHero() {
  const [copied, setCopied] = useState(false);
  const [surface, setSurface] = useState('cli');

  const handleCopyInstall = () => {
    if (typeof navigator !== 'undefined' && navigator.clipboard) {
      navigator.clipboard.writeText(INSTALL_CMD).then(() => {
        setCopied(true);
        setTimeout(() => setCopied(false), 1800);
      });
    }
  };

  return (
    <header className={styles.hero}>
      <div className="container">
        <div className={styles.heroInner}>
          <h1 className={styles.heroTitle}>
            Ship secure, contract-compliant APIs{' '}
            <span className={styles.heroTitleAccent}>without writing boilerplate tests.</span>
          </h1>

          <p className={styles.heroSubtitle}>
            CATS generates deterministic test cases, OWASP API security checks, and declarative
            YAML workflows from your OpenAPI spec in a single native binary, with built-in
            contract linting included. Designed for engineers in the terminal and ready for CI
            pipelines and AI coding agents.
          </p>

          <div className={styles.actions}>
            <Link className={styles.primaryButton} to="/docs/intro">
              Get Started →
            </Link>
            <Link className={styles.secondaryButton} to="/docs/fuzzers">
              Browse 283 Fuzzers &amp; Linters
            </Link>
            <Link className={styles.textLink} to="/docs/upgrading-to-16">
              16.0 migration guide
            </Link>
          </div>

          <div className={styles.installRow}>
            <div className={styles.installBox}>
              <code className={styles.installCode}>
                <span className={styles.installPrompt}>$</span> {INSTALL_CMD}
              </code>
              <button
                type="button"
                className={`${styles.installCopy} ${copied ? styles.installCopyDone : ''}`}
                onClick={handleCopyInstall}
                aria-label="Copy Homebrew install command">
                <CopyIcon copied={copied} />
                <span>{copied ? 'Copied' : 'Copy'}</span>
              </button>
            </div>
            <div className={styles.installAlt}>
              Also available as{' '}
              <Link to="/docs/getting-started/installation">
                native binaries (macOS, Linux) and Uber-JAR (Java 25+)
              </Link>
              .
            </div>
          </div>

          <div className={styles.showcase}>
            <div className={styles.showcaseBar}>
              <div className={styles.surfaceTabs} role="tablist" aria-label="CATS interfaces">
                <button
                  type="button"
                  role="tab"
                  aria-selected={surface === 'cli'}
                  className={`${styles.surfaceTab} ${surface === 'cli' ? styles.surfaceTabActive : ''}`}
                  onClick={() => setSurface('cli')}>
                  CLI Output
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={surface === 'tui'}
                  className={`${styles.surfaceTab} ${surface === 'tui' ? styles.surfaceTabActive : ''}`}
                  onClick={() => setSurface('tui')}>
                  Interactive TUI (--tui)
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={surface === 'html'}
                  className={`${styles.surfaceTab} ${surface === 'html' ? styles.surfaceTabActive : ''}`}
                  onClick={() => setSurface('html')}>
                  HTML Report
                </button>
              </div>
            </div>

            {surface === 'cli' && <CliPreview />}
            {surface === 'tui' && <TuiPreview />}
            {surface === 'html' && <HtmlReportPreview />}
          </div>
        </div>
      </div>
    </header>
  );
}

export default function Home() {
  const {siteConfig} = useDocusaurusContext();
  return (
    <Layout
      title={siteConfig.tagline}
      description="CATS is a deterministic OpenAPI fuzzer, contract linter, and stateful API security testing tool. Generate, run, and triage thousands of API tests without writing code.">
      <HomepageHero />
      <main>
        <HomepageFeatures />
      </main>
    </Layout>
  );
}

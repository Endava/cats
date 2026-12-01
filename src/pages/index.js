import React, {useState} from 'react';
import Link from '@docusaurus/Link';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import Layout from '@theme/Layout';
import HomepageFeatures from '@site/src/components/HomepageFeatures';

import styles from './index.module.css';

const INSTALL_CMD = 'brew tap endava/tap && brew install cats';

const STATS = [
  { value: '280+', label: 'Fuzzers & Contract Linters' },
  { value: '100+', label: 'Semantic Format Generators' },
  { value: '44', label: 'Continuous Random Mutators' },
  { value: 'Zero', label: 'Lines of Test Code Required' },
];

function HomepageHero() {
  const [copied, setCopied] = useState(false);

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
      <div className={styles.heroGlow} aria-hidden="true" />
      <div className="container">
        <div className={styles.heroInner}>
          <Link className={styles.badge} to="/docs/upgrading-to-16">
            <span className={styles.badgeDot} />
            <span>CATS 16.0 · OpenAPI Fuzzing &amp; Security</span>
            <span className={styles.badgeSep} aria-hidden="true">·</span>
            <span className={styles.badgeLink}>Upgrade guide →</span>
          </Link>

          <h1 className={styles.heroTitle}>
            Turn your OpenAPI spec into{' '}
            <span className={styles.heroTitleAccent}>thousands of API tests.</span>
          </h1>

          <p className={styles.heroSubtitle}>
            CATS reads your OpenAPI specification, correlates resource dependencies
            across endpoints, and runs thousands of deterministic boundary, security,
            contract, and stateful functional tests in seconds without writing a single
            line of test code.
          </p>

          <div className={styles.actions}>
            <Link className={styles.primaryButton} to="/docs/intro">
              Get Started
              <span className={styles.buttonArrow} aria-hidden="true">→</span>
            </Link>
            <Link className={styles.secondaryButton} to="/docs/fuzzers">
              Explore Capabilities
            </Link>
          </div>

          <div className={styles.terminalCard}>
            <div className={styles.terminalHeader}>
              <div className={styles.terminalDots} aria-hidden="true">
                <span />
                <span />
                <span />
              </div>
              <div className={styles.terminalTitle}>Terminal — cats workflow</div>
              <button
                type="button"
                className={styles.copyButton}
                onClick={handleCopyInstall}
                aria-label="Copy Homebrew install command">
                {copied ? 'Copied install cmd' : 'Copy install'}
              </button>
            </div>
            <pre className={styles.terminalBody}>
              <code>
                <span className={styles.cmdComment}># 1. Install via Homebrew</span>
                {'\n'}
                <span className={styles.cmdPrompt}>$</span> {INSTALL_CMD}
                {'\n\n'}
                <span className={styles.cmdComment}># 2. Score contract fuzzability (0–100) and verify live connectivity</span>
                {'\n'}
                <span className={styles.cmdPrompt}>$</span> cats analyze -c openapi.yml
                {'\n'}
                <span className={styles.cmdPrompt}>$</span> cats smoke -c openapi.yml -s http://localhost:8080 -H <span className={styles.cmdString}>'Authorization=$$API_AUTH'</span>
                {'\n\n'}
                <span className={styles.cmdComment}># 3. Run stateful wave fuzzing and triage problems</span>
                {'\n'}
                <span className={styles.cmdPrompt}>$</span> cats -c openapi.yml -s http://localhost:8080 --profile ci
                {'\n'}
                <span className={styles.cmdPrompt}>$</span> cats triage -r cats-report -c openapi.yml --verify -s http://localhost:8080
              </code>
            </pre>
          </div>

          <div className={styles.statsGrid}>
            {STATS.map((item) => (
              <div key={item.label} className={styles.statCell}>
                <div className={styles.statValue}>{item.value}</div>
                <div className={styles.statLabel}>{item.label}</div>
              </div>
            ))}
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

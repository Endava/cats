let selectedFilter = "All";
let selectedFuzzer = "All";
let selectedOperation = "";
let set = new Set();

const entityMap = {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
    '/': '&#x2F;',
    '`': '&#x60;',
    '=': '&#x3D;'
};

function escapeHtml(string) {
    return String(string).replace(/[&<>"'`=\/]/g, function (s) {
        return entityMap[s];
    });
}

// The embedded data contains every test, independent of how many rows have been rendered.
let testsTable = null;
let testsRenderHandle = null;
let testsRenderGeneration = 0;

function initializeTestsTable() {
    const data = document.getElementById('cats-test-data');
    if (!data || testsTable) return;
    const [rows, problems] = JSON.parse(data.textContent);
    testsTable = {rows, problems, matches: [], rendered: 0};
    rows.forEach(row => {
        row.searchText = [row[0], row[1], row[2], row[3], row[4], row[5], row[6], problems[row[8]]?.[0] || ''].join(' ').toUpperCase();
    });
    const fuzzerSelect = document.getElementById('fuzzerFilter');
    [...new Set(rows.map(row => row[1]))].sort().forEach(name => {
        const option = document.createElement('option');
        option.value = name;
        option.textContent = name;
        fuzzerSelect.appendChild(option);
    });
    fuzzerSelect.addEventListener('change', () => {
        selectedFuzzer = fuzzerSelect.value;
        populateTable();
    });
}

function testFilters() {
    return {
        result: (selectedFilter || 'All').toUpperCase(),
        fuzzer: (selectedFuzzer || 'All').toUpperCase(),
        query: (document.querySelector('.search-input')?.value || '').trim().toUpperCase(),
        problem: document.getElementById('problemFilter')?.value || '',
        operation: selectedOperation
    };
}

function matchesTest(row, filters) {
    return (filters.result === 'ALL' || row[5].toUpperCase().includes(filters.result))
        && (filters.fuzzer === 'ALL' || row[1].toUpperCase().includes(filters.fuzzer))
        && (!filters.query || row.searchText.includes(filters.query))
        && (!filters.problem || row[8] === filters.problem)
        && (!filters.operation || row[2].toUpperCase() + ' ' + row[3] === filters.operation);
}

function populateTable() {
    initializeTestsTable();
    if (!testsTable) return;
    cancelTestsRender();
    testsRenderGeneration++;
    const filters = testFilters();
    testsTable.matches = testsTable.rows.filter(row => matchesTest(row, filters));
    testsTable.rendered = 0;
    document.querySelector('#summaryTable tbody').replaceChildren();
    const clear = document.querySelector('.search-clear-btn');
    if (clear) clear.style.display = filters.query ? 'inline-block' : 'none';
    if (document.getElementById('tests-view').classList.contains('active')) renderTestsChunk(testsRenderGeneration, 100);
    else updateTestsRenderStatus();
}

function cancelTestsRender() {
    if (!testsRenderHandle) return;
    if (testsRenderHandle.idle) window.cancelIdleCallback(testsRenderHandle.id);
    else clearTimeout(testsRenderHandle.id);
    testsRenderHandle = null;
}

function scheduleTestsRender(generation) {
    const callback = () => {
        testsRenderHandle = null;
        renderTestsChunk(generation, 500);
    };
    testsRenderHandle = window.requestIdleCallback
        ? {id: window.requestIdleCallback(callback, {timeout: 100}), idle: true}
        : {id: setTimeout(callback, 0), idle: false};
}

function renderTestsChunk(generation, size) {
    if (!testsTable || generation !== testsRenderGeneration || !document.getElementById('tests-view').classList.contains('active')) return;
    const end = Math.min(testsTable.rendered + size, testsTable.matches.length);
    const template = document.createElement('template');
    template.innerHTML = testsTable.matches.slice(testsTable.rendered, end).map(testRowHtml).join('');
    document.querySelector('#summaryTable tbody').appendChild(template.content);
    testsTable.rendered = end;
    updateTestsRenderStatus();
    if (end < testsTable.matches.length) scheduleTestsRender(generation);
}

function updateTestsRenderStatus() {
    const complete = testsTable.rendered === testsTable.matches.length;
    const status = document.getElementById('tests-render-status');
    status.dataset.complete = String(complete);
    status.textContent = complete
        ? 'Showing ' + testsTable.matches.length.toLocaleString() + ' tests'
        : 'Showing ' + testsTable.rendered.toLocaleString() + ' of ' + testsTable.matches.length.toLocaleString() + ' matching tests…';
    document.getElementById('summaryTable').setAttribute('aria-busy', String(!complete));
}

function testRowHtml(row) {
    const [id, fuzzer, method, path, scenario, result, reason, switched, problemId, otherPage] = row;
    const key = id.replace(/ /g, '');
    const page = otherPage ?? key + '.html';
    const pageLink = page ? ' href="' + encodeURIComponent(page) + '" target="_blank" rel="noopener"' : '';
    const problem = testsTable.problems[problemId];
    const problemLink = problem ? '<a href="#' + escapeHtml(problem[1]) + '" class="problem-jump result-problem" title="' + escapeHtml(problem[0]) + '">' + escapeHtml(problem[0]) + '</a>' : '';
    const pathHtml = escapeHtml(path).replace(/&#x2F;/g, '/<wbr>').replace(/(\{[^}]+})/g, '<span class="param-tok">$1</span>');
    return '<tr data-id="' + escapeHtml(key) + '" data-page="' + escapeHtml(page) + '" data-problem="' + escapeHtml(problemId) + '" data-operation="' + escapeHtml(method.toUpperCase() + ' ' + path) + '">'
        + '<td><a' + pageLink + '>' + escapeHtml(id) + '</a></td>'
        + '<td class="fuzzer-cell">' + escapeHtml(fuzzer) + '</td><td><span class="active rounded rounded-' + escapeHtml(method) + '">' + escapeHtml(method) + '</span>'
        + '<span class="active rounded path">' + pathHtml + '</span><span class="scenario">' + escapeHtml(scenario) + '</span></td>'
        + '<td><label class="test-result result-' + escapeHtml(result) + '">' + escapeHtml(result) + '</label></td>'
        + '<td class="result-details-cell"><div class="result-reason" title="' + escapeHtml(reason) + '">'
        + (switched ? '<span class="result-warn"> ⚠ </span>' : '') + escapeHtml(reason) + '</div>' + problemLink + '</td></tr>';
}

function handleFilter(filter) {
    selectedFilter = filter || "All";
    populateTable();
}

function handleSearch() {
    populateTable();
}

function clearSearch() {
    const searchInput = document.querySelector('.search-input');
    if (searchInput) {
        searchInput.value = '';
    }
    populateTable();
}

document.addEventListener('DOMContentLoaded', function () {
    document.querySelectorAll("#summary span.menu").forEach(function (menuSpan) {
        menuSpan.addEventListener("click", function (e) {
            e.preventDefault();
            document.querySelectorAll("#summary span.menu.active").forEach(el => el.classList.remove("active"));
            selectedFilter = menuSpan.getAttribute('data-filtered') || "All";
            menuSpan.classList.add("active");
            selectedFuzzer = "All";
            const fuzzerSelect = document.getElementById('fuzzerFilter');
            if (fuzzerSelect) fuzzerSelect.value = 'All';

            handleFilter(selectedFilter);
            set.clear();
            set.add("All");
        });
    });

    const searchInput = document.querySelector('.search-input');
    if (searchInput) {
        searchInput.addEventListener('input', handleSearch);
        if (searchInput.value.trim() !== '') {
            handleSearch();
        } else {
            const clearButton = document.querySelector('.search-clear-btn');
            if (clearButton) {
                clearButton.style.display = 'none';
            }
        }
    }
});

//theme
const themeToggleBtn = document.getElementById('theme-toggle');
const body = document.body;
const logoWhite = document.querySelector('.logo-white');
const logoDark = document.querySelector('.logo-dark');
const themeIconLight = document.querySelector('.theme-icon-light');
const themeIconDark = document.querySelector('.theme-icon-dark');
const timeWhite = document.querySelector('.time-white');
const timeDark = document.querySelector('.time-dark');
const methodsWhite = document.querySelector('.methods-white');
const methodsDark = document.querySelector('.methods-dark');
const fuzzersWhite = document.querySelector('.fuzzers-white');
const fuzzersDark = document.querySelector('.fuzzers-dark');
const linkWhite = document.querySelector('.link-white');
const linkDark = document.querySelector('.link-dark');

function updateChartThemes(isDark) {
    const tickColor = isDark ? '#D1D5DB' : '#374151';
    const gridColor = isDark ? 'rgba(255, 255, 255, 0.08)' : 'rgba(0, 0, 0, 0.07)';
    if (typeof myChart !== "undefined" && myChart.data && myChart.data.datasets[0]) {
        myChart.data.datasets[0].borderColor = isDark ? '#1A1A1A' : '#FFFFFF';
        myChart.update();
    }
    [typeof responseCodeChart !== "undefined" ? responseCodeChart : null,
     typeof topFailingPathsChart !== "undefined" ? topFailingPathsChart : null].forEach(chart => {
        if (chart && chart.options && chart.options.scales) {
            Object.values(chart.options.scales).forEach(axis => {
                if (axis.ticks) axis.ticks.color = tickColor;
                if (axis.title) axis.title.color = tickColor;
                if (axis.grid) axis.grid.color = gridColor;
            });
            chart.update();
        }
    });
}

function enableDarkMode() {
    body.classList.add('dark-mode');
    updateChartThemes(true);

    hideElement(logoWhite);
    hideElement(themeIconDark);
    hideElement(timeWhite);
    hideElement(methodsWhite);
    hideElement(fuzzersWhite);
    hideElement(linkWhite);

    displayElement(logoDark);
    displayElement(themeIconLight);
    displayElement(timeDark);
    displayElement(methodsDark);
    displayElement(fuzzersDark);
    displayElement(linkDark);
}

function enableLightMode() {
    body.classList.remove('dark-mode');
    updateChartThemes(false);

    displayElement(logoWhite);
    displayElement(themeIconDark);
    displayElement(timeWhite);
    displayElement(methodsWhite);
    displayElement(fuzzersWhite);
    displayElement(linkWhite);

    hideElement(logoDark);
    hideElement(themeIconLight);
    hideElement(timeDark);
    hideElement(methodsDark);
    hideElement(fuzzersDark);
    hideElement(linkDark);
}

function displayElement(element) {
    if (element) {
        element.style.display = 'block';
    }
}

function hideElement(element) {
    if (element) {
        element.style.display = 'none';
    }
}

function setSavedTheme(theme) {
    try {
        localStorage.setItem('cats-report-theme', theme);
    } catch (_) {
        // Ignore storage errors in restricted contexts
    }
}

function getSavedTheme() {
    try {
        return localStorage.getItem('cats-report-theme');
    } catch (_) {
        return null;
    }
}

function toggleTheme() {
    if (body.classList.contains('dark-mode')) {
        enableLightMode();
        setSavedTheme('light');
    } else {
        enableDarkMode();
        setSavedTheme('dark');
    }
}

const savedTheme = getSavedTheme();
const prefersDarkMode = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
if (savedTheme === 'dark' || (savedTheme === null && prefersDarkMode)) {
    enableDarkMode();
} else {
    enableLightMode();
}

window.addEventListener('storage', function (event) {
    if (event.key === 'cats-report-theme') {
        if (event.newValue === 'dark') {
            enableDarkMode();
        } else if (event.newValue === 'light') {
            enableLightMode();
        }
    }
});

// Show the button after the initial rendering
if (themeToggleBtn) {
    themeToggleBtn.style.display = 'block';
    themeToggleBtn.addEventListener('click', toggleTheme);
}


function showReportTab(tab, panelId) {
    const section = tab.closest('.tabbed-section');
    section.querySelectorAll('.code-area').forEach(panel => panel.classList.remove('active'));
    section.querySelectorAll('.tab').forEach(candidate => candidate.classList.remove('active'));

    const selectedPanel = document.getElementById(panelId);
    if (selectedPanel) {
        selectedPanel.classList.add('active');
        tab.classList.add('active');
    }
}

function copyActiveTab(button) {
    const activePanel = button.closest('.tabbed-section').querySelector('.code-area.active');
    copyElement(activePanel, button);
}

function copyCode(codeAreaId, copyButton) {
    const codeArea = document.getElementById(codeAreaId);
    copyElement(codeArea, copyButton);
}

function copyElement(element, copyButton) {
    const codeText = element.innerText;

    const tempTextarea = document.createElement('textarea');
    tempTextarea.value = codeText;
    document.body.appendChild(tempTextarea);
    tempTextarea.select();
    document.execCommand('copy');
    document.body.removeChild(tempTextarea);

    if (!copyButton.dataset.origText) {
        copyButton.dataset.origText = copyButton.textContent;
    }
    copyButton.textContent = 'Copied';
    copyButton.classList.add("copied");
    setTimeout(() => {
        copyButton.textContent = copyButton.dataset.origText;
        copyButton.classList.remove("copied");
    }, 2000);
}

function highlightJsonText(raw) {
    if (!raw) return '';
    const trimmed = raw.trim();
    if (!trimmed.startsWith('{') && !trimmed.startsWith('[')) {
        return null;
    }
    const escaped = raw
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;');
    return escaped.replace(/("(\\u[a-zA-Z0-9]{4}|\\[^u]|[^\\"])*"(\s*:)?|\b(true|false|null)\b|-?\d+(?:\.\d*)?(?:[eE][+\-]?\d+)?)/g, function (match) {
        let cls = 'json-num';
        if (/^"/.test(match)) {
            cls = /:$/.test(match) ? 'json-key' : 'json-str';
        } else if (/true|false|null/.test(match)) {
            cls = 'json-bool';
        }
        return '<span class="' + cls + '">' + match + '</span>';
    });
}

document.addEventListener('DOMContentLoaded', function () {
    document.querySelectorAll('.path, .link_text').forEach(el => {
        if (el.children.length === 0 && el.textContent) {
            const escaped = el.textContent
                .replace(/&/g, '&amp;')
                .replace(/</g, '&lt;')
                .replace(/>/g, '&gt;');
            el.innerHTML = escaped
                .replace(/\//g, '/<wbr>')
                .replace(/(\{[^}]+\})/g, '<span class="param-tok">$1</span>');
        }
    });

    document.querySelectorAll('#request-payload code, #request-headers code, #response-body code, #response-headers code').forEach(codeEl => {
        if (codeEl.children.length === 0 && codeEl.textContent) {
            const highlighted = highlightJsonText(codeEl.textContent);
            if (highlighted !== null) {
                codeEl.innerHTML = highlighted;
            }
        }
    });

    document.querySelectorAll('#request-curl code').forEach(codeEl => {
        if (codeEl.children.length === 0 && codeEl.textContent) {
            codeEl.innerHTML = formatAndHighlightCurl(codeEl.textContent);
        }
    });

    renderProblemBanner();
});

function formatAndHighlightCurl(raw) {
    const lines = raw.split(/\r?\n/)
        .map(line => line.trim())
        .filter(line => line.length > 0 && line !== '\\');

    return lines.map((line, idx) => {
        const hasTrailingSlash = line.endsWith('\\');
        const core = (hasTrailingSlash ? line.slice(0, -1).trim() : line)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;');
        const indent = idx === 0 ? '' : '  ';
        const slashHtml = hasTrailingSlash ? ' <span class="curl-Slash">\\</span>' : '';

        if (idx === 0 && core.startsWith('curl')) {
            const colored = core
                .replace(/^curl\s+/, '<span class="curl-cmd">curl</span> ')
                .replace(/(-X)\s+(\S+)/, '<span class="curl-flag">$1</span> <span class="curl-method">$2</span>');
            return indent + colored + slashHtml;
        }
        if (core.startsWith('-H ')) {
            const headerPart = core.slice(3).trim();
            const coloredHeader = headerPart.replace(/^(&quot;|"|')([^:]+):\s*(.*)(\1)$/,
                '$1<span class="json-key">$2</span>: <span class="json-str">$3</span>$4');
            return indent + '<span class="curl-flag">-H</span> ' + coloredHeader + slashHtml;
        }
        if (core.startsWith('-d ')) {
            const bodyPart = core.slice(3).trim();
            return indent + '<span class="curl-flag">-d</span> <span class="json-str">' + bodyPart + '</span>' + slashHtml;
        }
        if (/^https?:\/\//.test(core) || /^'https?:\/\//.test(core) || /^"https?:\/\//.test(core)) {
            return indent + '<span class="curl-url">' + core + '</span>' + slashHtml;
        }
        return indent + core + slashHtml;
    }).join('\n');
}

function renderProblemBanner() {
    const banner = document.getElementById('problem-banner');
    if (!banner || !window.CATS_PROBLEMS) {
        return;
    }
    const testKey = banner.getAttribute('data-test-key');
    const reference = testKey ? window.CATS_PROBLEMS[testKey] : null;
    const problem = reference ? window.CATS_PROBLEMS_INDEX?.[reference.problem] : null;
    const entry = problem ? {...problem, fields: reference.fields} : null;
    if (!entry) {
        return;
    }
    const others = Number(entry.count) - 1;
    const lead = others > 0
        ? 'Same problem as ' + others + ' other test' + (others === 1 ? '' : 's') + ':'
        : 'No other test has this problem:';
    const spread = (entry.kind === 'STATUS_CODE' || entry.kind === 'ACCEPTED_REQUEST') && Number(entry.operations) > 1
        ? ' on ' + Number(entry.operations) + ' operations' : '';
    const fields = entry.kind === 'ACCEPTED_REQUEST' && entry.fields && entry.fields.length > 0
        ? '; this test fuzzed ' + entry.fields.map(escapeHtml).join(', ') : '';
    const link = window.CATS_PROBLEMS_PAGE && entry.anchor
        ? ' &rarr; <a href="index.html#' + encodeURIComponent(entry.anchor) + '" class="anchor-tag">view problem</a>' : '';
    banner.innerHTML = '<span><strong>' + lead + '</strong> ' + escapeHtml(entry.title) + spread + fields + link + '</span>';
    const row = document.getElementById('problem-row');
    if (row) {
        row.style.display = '';
    }
    banner.style.display = '';
}

let activeProblemFilter = 'all';

function showReportView(viewId) {
    document.querySelectorAll('.report-view').forEach(view => view.classList.toggle('active', view.id === viewId));
    document.querySelectorAll('.report-tab').forEach(tab => {
        const selected = tab.getAttribute('data-view') === viewId;
        tab.classList.toggle('active', selected);
        tab.setAttribute('aria-selected', String(selected));
    });
    cancelTestsRender();
    if (viewId === 'tests-view' && testsTable && testsTable.rendered < testsTable.matches.length) {
        renderTestsChunk(testsRenderGeneration, 100);
    }
}

function showProblemPivot(pivotId) {
    const filters = document.getElementById('problemCardFilters');
    if (filters) {
        filters.hidden = pivotId !== 'pivot-problem';
    }
    document.querySelectorAll('.problem-pivot').forEach(pivot => pivot.classList.toggle('active', pivot.id === pivotId));
    document.querySelectorAll('input[name="problem-pivot"]').forEach(radio => {
        radio.checked = radio.value === pivotId;
    });
}

function jumpToProblem(anchor) {
    const card = document.getElementById(anchor);
    if (!card) {
        return;
    }
    showReportView('problems-view');
    showProblemPivot('pivot-problem');
    activeProblemFilter = 'all';
    document.querySelectorAll('.problem-filter-btn').forEach(button =>
        button.classList.toggle('active', button.getAttribute('data-problem-filter') === 'all'));
    const search = document.getElementById('problemSearchInput');
    if (search) search.value = '';
    filterProblems();
    card.scrollIntoView({behavior: 'smooth', block: 'start'});
    card.classList.remove('problem-card-highlight');
    void card.offsetWidth;
    card.classList.add('problem-card-highlight');
    clearTimeout(card.highlightTimer);
    card.highlightTimer = setTimeout(() => card.classList.remove('problem-card-highlight'), 2700);
}

function showTestsOfProblem(problemId, operation) {
    const select = document.getElementById('problemFilter');
    if (select) {
        select.value = problemId;
    }
    resetTestFilters();
    updateProblemSelection();
    selectedOperation = operation || "";
    const chip = document.getElementById('operationFilterChip');
    if (chip) {
        chip.style.display = selectedOperation ? '' : 'none';
        chip.innerHTML = selectedOperation
            ? 'Operation: <code>' + escapeHtml(selectedOperation) + '</code> <button type="button" onclick="clearOperationFilter()">&times;</button>' : '';
    }
    showReportView('tests-view');
    populateTable();
    window.scrollTo({top: document.getElementById('tests-view').offsetTop, behavior: 'smooth'});
}

function resetTestFilters() {
    selectedFilter = "All";
    selectedFuzzer = "All";
    const fuzzerSelect = document.getElementById('fuzzerFilter');
    if (fuzzerSelect) fuzzerSelect.value = 'All';
    const search = document.querySelector('.search-input');
    if (search) search.value = '';
    document.querySelectorAll('#summary span.menu').forEach(menu =>
        menu.classList.toggle('active', menu.getAttribute('data-filtered') === 'All'));
}

function updateProblemSelection() {
    const select = document.getElementById('problemFilter');
    if (select) {
        select.title = select.selectedOptions[0]?.title || 'Filter by problem';
    }
}

function clearOperationFilter() {
    selectedOperation = "";
    const chip = document.getElementById('operationFilterChip');
    if (chip) {
        chip.style.display = 'none';
    }
    populateTable();
}

function filterProblems() {
    const input = document.getElementById('problemSearchInput');
    const query = input ? input.value.trim().toLowerCase() : '';
    document.querySelectorAll('.problem-card').forEach(card => {
        const level = card.getAttribute('data-level');
        const matchesFilter = activeProblemFilter === 'all'
            || (activeProblemFilter === '5xx' && card.getAttribute('data-is5xx') === 'true')
            || (activeProblemFilter === 'warn' && (level === 'warn' || card.getAttribute('data-has-warn') === 'true'))
            || activeProblemFilter === level;
        const matchesQuery = !query || card.textContent.toLowerCase().includes(query);
        card.style.display = matchesFilter && matchesQuery ? '' : 'none';
    });
}

function copyProblemId(button) {
    const id = button.getAttribute('data-copy');
    if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(id).catch(() => undefined);
    }
    button.classList.add('copied');
    setTimeout(() => button.classList.remove('copied'), 1500);
}

document.addEventListener('click', function (event) {
    const row = event.target.closest('#summaryTable tr[data-id]');
    if (row && !event.target.closest('a')) {
        const page = row.getAttribute('data-page');
        if (page) window.open(page, '_blank');
        return;
    }
    const target = event.target.closest('.report-tab, .problem-jump, .problem-view-tests, .problem-view-all, .problem-copy, .problem-filter-btn');
    if (!target) {
        return;
    }
    if (target.classList.contains('report-tab')) {
        showReportView(target.getAttribute('data-view'));
    } else if (target.classList.contains('problem-jump')) {
        event.preventDefault();
        const anchor = target.getAttribute('href').substring(1);
        history.replaceState(null, '', '#' + anchor);
        jumpToProblem(anchor);
    } else if (target.classList.contains('problem-view-tests') || target.classList.contains('problem-view-all')) {
        event.preventDefault();
        showTestsOfProblem(target.getAttribute('data-problem'), target.getAttribute('data-operation'));
    } else if (target.classList.contains('problem-copy')) {
        copyProblemId(target);
    } else {
        activeProblemFilter = target.getAttribute('data-problem-filter');
        document.querySelectorAll('.problem-filter-btn').forEach(button => button.classList.toggle('active', button === target));
        filterProblems();
    }
});

document.addEventListener('DOMContentLoaded', function () {
    document.querySelectorAll('input[name="problem-pivot"]').forEach(radio =>
        radio.addEventListener('change', () => showProblemPivot(radio.value)));
    const problemSearch = document.getElementById('problemSearchInput');
    if (problemSearch) {
        problemSearch.addEventListener('input', filterProblems);
    }
    const problemSelect = document.getElementById('problemFilter');
    if (problemSelect) {
        problemSelect.addEventListener('change', () => {
            updateProblemSelection();
            selectedOperation = "";
            clearOperationFilter();
        });
    }
    initializeTestsTable();
    if (window.location.hash && window.location.hash.startsWith('#problem-')) {
        jumpToProblem(decodeURIComponent(window.location.hash.substring(1)));
    }
    populateTable();
});

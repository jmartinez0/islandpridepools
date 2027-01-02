const filters = document.querySelector('#filters');
let displayedFilters = new URLSearchParams(new FormData(filters)).toString();
const directoryKey = `directory:${location.pathname}`;
let timer;
let request;
filters.addEventListener('submit', event => {
    event.preventDefault();
    search();
});
filters.elements.status?.addEventListener('change', () => search());
filters.elements.method?.addEventListener('change', () => search());
filters.elements.type?.addEventListener('change', () => search());
document.querySelector('main').addEventListener('click', event => {
    const row = event.target.closest('#results tbody tr');
    if (row && !event.target.closest('a, button') && window.getSelection().isCollapsed) {
        row.querySelector('a, button')?.click();
        return;
    }
    const button = event.target.closest('#results button[data-sort], #results button[data-page]');
    if (button) search(button.dataset);
});
filters.elements.q?.addEventListener('input', event => {
    if (!event.target.value) return search();
    clearTimeout(timer);
    request?.abort();
    timer = setTimeout(search, 300);
});

async function search(options = {}) {
    clearTimeout(timer);
    request?.abort();
    const results = document.querySelector('#results');
    request = new AbortController();
    const { signal } = request;
    const url = new URL(filters.action);
    const values = new URLSearchParams(new FormData(filters));
    const filterKey = values.toString();
    if (options.page && filterKey !== displayedFilters) options = {};
    url.search = new URLSearchParams({
        ...Object.fromEntries(values),
        ...results.dataset,
        ...options,
    });
    try {
        const response = await fetch(url, { signal });
        if (!response.ok) throw new Error(response.statusText);
        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        if (signal.aborted) return;
        const nextResults = page.querySelector('#results');
        if (!nextResults) throw new Error('Missing directory results');
        results.replaceWith(nextResults);
        displayedFilters = filterKey;
        rememberDirectory(url.search);
    } catch (error) {
        if (!signal.aborted) results.querySelector('[role="status"]').textContent = 'Could not load results. Try again.';
    }
}

function rememberDirectory(query) {
    try {
        sessionStorage.setItem(directoryKey, query);
    } catch {
        // Browsers can disable storage; filtering still works without it.
    }
}

function restoreDirectory() {
    if (location.search) return rememberDirectory(location.search);
    let saved;
    try {
        saved = sessionStorage.getItem(directoryKey);
    } catch {
        return;
    }
    if (!saved) return;
    const params = new URLSearchParams(saved);
    for (const field of filters.elements) {
        if (!field.name || !params.has(field.name)) continue;
        const value = params.get(field.name);
        if (field.options && !Array.from(field.options).some(option => option.value === value)) continue;
        field.value = value;
    }
    displayedFilters = new URLSearchParams(new FormData(filters)).toString();
    const options = {};
    for (const key of ['sort', 'dir', 'page']) {
        if (params.has(key)) options[key] = params.get(key);
    }
    search(options);
}

// Restore before the custom-date dialog initializes its applied range.
restoreDirectory();

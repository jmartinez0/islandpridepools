const filters = document.querySelector('#filters');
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
    url.search = new URLSearchParams({
        ...Object.fromEntries(new FormData(filters)),
        ...results.dataset,
        ...options,
    });
    try {
        const response = await fetch(url, { signal });
        if (!response.ok) throw new Error(response.statusText);
        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        if (signal.aborted) return;
        results.replaceWith(page.querySelector('#results'));
    } catch (error) {
        if (!signal.aborted) results.querySelector('[role="status"]').textContent = 'Could not load results. Try again.';
    }
}

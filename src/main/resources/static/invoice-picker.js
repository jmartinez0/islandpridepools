var invoicePicker = (() => {
    let options, add, choices, owner;
    let nextId = 0;
    let initialCustomers;

    function setup() {
        options = document.getElementById('invoice-options');
        add = options.querySelector('#choice-add');
        choices = options.querySelector('#choices');
        initialCustomers = choices.cloneNode(true);
        options.addEventListener('scroll', () => {
            const more = choices.lastElementChild;
            if (more?.dataset.page && !more.dataset.retry && options.scrollTop + options.clientHeight >= options.scrollHeight - 1) {
                owner?.nextPage(more);
            }
        });
        options.addEventListener('mousedown', event => event.preventDefault());
        options.addEventListener('click', event => {
            const option = event.target.closest('[role="option"]');
            if (option) owner?.choose(option);
        });
    }

    return function invoicePicker(input, kind, onSelect, onAdd) {
        if (!options) setup();
        const initial = kind === 'customers' ? initialCustomers : document.getElementById('products-options').content;
        let rendered = kind === 'customers';
        const picker = {close, choose, nextPage};
        let active, timer, request;

        function validate() {
            input.setCustomValidity(input.value && !input.dataset.id
                ? `Select a ${kind.slice(0, -1)} from the list.` : '');
        }

        function highlight(option) {
            active?.removeAttribute('aria-selected');
            active = option;
            if (!active) return input.removeAttribute('aria-activedescendant');
            active.id ||= `invoice-choice-${++nextId}`;
            active.setAttribute('aria-selected', 'true');
            input.setAttribute('aria-activedescendant', active.id);
            active.scrollIntoView({block: 'nearest'});
        }

        function cancel() {
            clearTimeout(timer);
            request?.abort();
            request = null;
            input.removeAttribute('aria-busy');
        }

        function close() {
            if (owner !== picker) return;
            cancel();
            highlight(null);
            owner = null;
            options.hidePopover();
            input.style.anchorName = '';
            input.setAttribute('aria-expanded', 'false');
        }

        function select(item) {
            close();
            input.value = item?.name ?? '';
            if (item) input.dataset.id = item.id;
            else delete input.dataset.id;
            validate();
            onSelect(item);
        }

        function query() {
            return input.dataset.id ? '' : input.value.trim();
        }

        function choose(option) {
            if (option === add) {
                const text = query();
                close();
                input.blur();
                onAdd(text, select);
            } else if (option.dataset.page) {
                highlight(option);
                nextPage(option);
            } else {
                select(option.dataset);
            }
        }

        function nextPage(more) {
            if (!request) load(query(), more);
        }

        async function load(q, more) {
            request = new AbortController();
            const {signal} = request;
            input.setAttribute('aria-busy', 'true');
            const params = new URLSearchParams({q, page: more?.dataset.page ?? 1});
            try {
                const response = await fetch(`/invoices/${kind}?${params}`, {signal});
                if (!response.ok) throw new Error(response.statusText);
                const html = await response.text();
                if (signal.aborted) return;
                const template = document.createElement('template');
                template.innerHTML = html;
                const first = template.content.firstElementChild;
                if (more) more.replaceWith(template.content);
                else choices.replaceChildren(template.content);
                if (more ? active === more : !active) highlight(first);
            } catch {
                if (signal.aborted) return;
                const retry = more ?? document.createElement('div');
                retry.setAttribute('role', 'option');
                retry.dataset.page ??= '1';
                retry.dataset.retry = 'true';
                retry.textContent = `Could not load ${kind}. Retry`;
                if (!more) choices.replaceChildren(retry);
            } finally {
                if (!signal.aborted) {
                    request = null;
                    input.removeAttribute('aria-busy');
                }
            }
        }

        function show(delay = 0) {
            if (owner !== picker) owner?.close();
            owner = picker;
            cancel();
            highlight(null);
            const q = query();
            if (q) choices.replaceChildren();
            else if (!rendered) choices.replaceChildren(...initial.cloneNode(true).childNodes);
            rendered = false;
            input.style.anchorName = '--invoice-picker';
            if (!options.matches(':popover-open')) options.showPopover();
            options.scrollTop = 0;
            input.setAttribute('aria-expanded', 'true');
            if (q) {
                input.setAttribute('aria-busy', 'true');
                timer = setTimeout(() => load(q), delay);
            }
        }

        input.setAttribute('role', 'combobox');
        input.setAttribute('aria-controls', options.id);
        input.setAttribute('aria-autocomplete', 'list');
        input.setAttribute('aria-expanded', 'false');
        validate();

        function focus() {
            if (owner !== picker) show();
            if (input.dataset.id) input.select();
        }

        input.addEventListener('focus', focus);
        input.addEventListener('click', focus);
        input.addEventListener('blur', close);
        input.addEventListener('input', () => {
            const text = input.value;
            if (input.dataset.id) {
                delete input.dataset.id;
                onSelect(null);
                if (input.value !== text) input.value = text;
            }
            validate();
            if (document.activeElement === input) show(250);
        });
        input.addEventListener('keydown', event => {
            if (event.isComposing) return;
            if (event.key === 'Escape' && owner === picker) {
                event.preventDefault();
                close();
            } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
                event.preventDefault();
                if (owner !== picker) show();
                if (input.hasAttribute('aria-busy')) return;
                if (!active) highlight(onAdd ? add : choices.firstElementChild);
                else if (event.key === 'ArrowDown') {
                    highlight((active === add ? choices.firstElementChild : active.nextElementSibling) ?? active);
                } else {
                    highlight(active.previousElementSibling ?? (onAdd ? add : active));
                }
            } else if (event.key === 'Enter' && owner === picker) {
                event.preventDefault();
                if (active) choose(active);
            }
        });
        if (document.activeElement === input) focus();
        return select;
    };
})();

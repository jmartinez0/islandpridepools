'use strict';

(() => {
    const form = document.querySelector('#statement');
    const fields = form.querySelector('fieldset');
    const customer = fields.querySelector('#customer');
    const email = fields.querySelector('#email');
    const type = fields.querySelector('#type');
    const start = fields.querySelector('#start-field');
    const preview = form.querySelector('#preview');
    const print = form.querySelector('#print');
    const error = form.querySelector('#error');
    const remove = document.querySelector('#delete-statement');
    const origin = Number(new URLSearchParams(location.search).get('customer'));
    const originCustomer = Number.isSafeInteger(origin) && origin > 0 ? origin : undefined;
    let current = customer.dataset.id ? {id: customer.dataset.id, name: customer.value} : null;

    let request;

    function message(name) {
        const number = fields.querySelector('#statement-number').textContent;
        fields.querySelector('#subject').value = name ? `Statement #${number} from Island Pride Pools Inc.` : '';
        fields.querySelector('#body').value = name ? `Hi ${name},\n\nPlease find your statement attached.\n\nThank you,\nIsland Pride Pools` : '';
    }

    function parameters() {
        return {
            customerId: Number(customer.dataset.id),
            statementDate: isoDate(fields.querySelector('#statementDate')),
            type: type.value,
            startDate: start.hidden ? null : isoDate(fields.querySelector('#startDate')),
            endDate: isoDate(fields.querySelector('#endDate'))
        };
    }

    async function updatePreview() {
        request?.abort();
        preview.removeAttribute('aria-busy');
        preview.replaceChildren();
        print.disabled = true;
        error.textContent = '';
        start.hidden = type.value === 'OPEN_ITEM';
        for (const control of start.querySelectorAll('input, button')) control.disabled = start.hidden;
        const data = parameters();
        if (!data.customerId || !data.statementDate || !data.endDate || (!start.hidden && !data.startDate)) return;

        const params = new URLSearchParams({...data, startDate: data.startDate ?? ''});
        if (form.dataset.id) params.set('id', form.dataset.id);
        request = new AbortController();
        const {signal} = request;
        preview.setAttribute('aria-busy', 'true');
        try {
            const response = await fetch(`/statements/preview?${params}`, {signal});
            if (!response.ok) throw new Error((await response.json()).error);
            const paper = await response.text();
            if (signal.aborted) return;
            preview.innerHTML = paper;
            print.disabled = false;
        } catch (failure) {
            if (!signal.aborted) error.textContent = failure.message || 'Could not load statement.';
        } finally {
            if (!signal.aborted) preview.removeAttribute('aria-busy');
        }
    }

    function warn(event) {
        event.preventDefault();
        event.returnValue = true;
    }

    function edited() {
        window.addEventListener('beforeunload', warn);
    }

    function selectCustomer(item) {
        // Search temporarily clears the picker ID. Confirm only a committed change.
        if (item && item.id !== current?.id) {
            if (current && form.dataset.id && !confirm('Change the customer on this draft? The email fields will be reset.')) {
                restoreCustomer(current);
                return;
            }
            current = {...item};
            email.value = item.email ?? '';
            message(item.name);
            edited();
        }
        updatePreview();
    }

    async function save(event) {
        event.preventDefault();
        if (fields.disabled) return;
        const send = event.submitter?.id === 'send';
        email.required = send;
        if (!form.reportValidity() || !validDates(form)) return;
        const recipient = email.value.trim();
        if (send && !confirm(`Simulate sending this statement to ${recipient}? No email will be sent.`)) return;
        const body = JSON.stringify({...parameters(), send, email: recipient, originCustomer, updatedAt: form.dataset.updatedAt});
        error.textContent = '';
        fields.disabled = true;
        const buttons = document.querySelectorAll('#statement > footer button[type="submit"], #delete-statement button');
        for (const button of buttons) button.disabled = true;
        try {
            const response = await fetch(form.action, {
                method: 'POST', headers: {'Content-Type': 'application/json'}, body
            });
            const result = await response.json();
            if (!response.ok || !result.url) throw new Error(result.error);
            window.removeEventListener('beforeunload', warn);
            location.replace(result.url);
        } catch (failure) {
            error.textContent = failure.message || 'Could not save statement.';
            fields.disabled = false;
            for (const button of buttons) button.disabled = false;
        }
    }

    print.addEventListener('click', () => window.print());
    form.addEventListener('submit', save);
    message(current?.name);
    if (fields.disabled) return;

    const restoreCustomer = invoicePicker(customer, 'customers', selectCustomer, null);
    fields.addEventListener('input', event => {
        edited();
        if (event.target.matches('.invoice-date, #type')) updatePreview();
    });

    if (remove && originCustomer) {
        const input = document.createElement('input');
        input.type = 'hidden';
        input.name = 'originCustomer';
        input.value = originCustomer;
        remove.append(input);
    }
    remove?.addEventListener('submit', event => {
        if (!confirm('Delete this draft statement?')) event.preventDefault();
        else window.removeEventListener('beforeunload', warn);
    });
    if (!current) customer.focus();
    else if (!preview.firstElementChild) updatePreview();
})();

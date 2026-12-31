'use strict';

function isoDate(field) {
    const match = /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/.exec(field.value.trim());
    if (!match || match[3] === '0000') return null;
    const [, month, day, year] = match;
    const iso = `${year}-${month.padStart(2, '0')}-${day.padStart(2, '0')}`;
    // Reject dates JavaScript would roll into the next month, such as February 30.
    const parsed = new Date(iso);
    return Number.isFinite(parsed.getTime()) && parsed.toISOString().startsWith(iso) ? iso : null;
}

function displayDate(iso) {
    if (!iso) return '';
    const [year, month, day] = iso.split('-');
    return `${month}/${day}/${year}`;
}

function validDates(form) {
    for (const field of form.querySelectorAll('.invoice-date:enabled')) {
        if (!field.required && !field.value.trim()) continue;
        if (!isoDate(field)) {
            field.setCustomValidity('Enter a valid date in MM/DD/YYYY format.');
            field.reportValidity();
            return false;
        }
    }
    return true;
}

document.addEventListener('click', event => {
    const button = event.target.closest('.date-picker button');
    if (!button) return;
    const picker = button.nextElementSibling;
    const input = button.parentElement.parentElement.querySelector('.invoice-date');
    picker.value = isoDate(input) ?? '';
    picker.showPicker();
});

document.addEventListener('input', event => {
    const field = event.target;
    if (field.matches('.invoice-date')) field.setCustomValidity('');
    if (!field.matches('.date-picker input')) return;
    const input = field.parentElement.parentElement.querySelector('.invoice-date');
    input.value = displayDate(field.value);
    input.dispatchEvent(new Event('input', {bubbles: true}));
    input.dispatchEvent(new Event('change', {bubbles: true}));
});

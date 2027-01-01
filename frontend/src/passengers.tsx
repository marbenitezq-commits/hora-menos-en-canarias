import type { Mode } from './api';
import { useI18n } from './i18n';
import { useEffect, useRef, useState, type KeyboardEvent } from 'react';

export const modes: { id: Mode; label: string }[] = [
  { id: 'FERRY', label: 'Ferri' },
  { id: 'FLIGHT', label: 'Avión' },
];

export function StyledSelect({ value, options, placeholder, onChange, disabled = false, ariaLabel, invalid = false }: {
  value: string;
  options: { value: string; label: string; disabled?: boolean }[];
  placeholder: string;
  onChange: (value: string) => void;
  disabled?: boolean;
  ariaLabel: string;
  invalid?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const current = options.find((option) => option.value === value)?.label ?? placeholder;
  useEffect(() => {
    const close = (event: MouseEvent) => { if (!root.current?.contains(event.target as Node)) setOpen(false); };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, []);
  useEffect(() => {
    if (!open) return;
    const enabled = root.current?.querySelectorAll<HTMLButtonElement>('.styled-select-option:not([disabled])');
    (root.current?.querySelector<HTMLButtonElement>('.styled-select-option.selected:not([disabled])') ?? enabled?.[0])?.focus();
  }, [open]);
  function handleKeys(event: KeyboardEvent<HTMLDivElement>) {
    if (event.key === 'Tab') { setOpen(false); return; }
    if (event.key === 'Escape' && open) {
      event.preventDefault();
      setOpen(false);
      root.current?.querySelector<HTMLButtonElement>('.styled-select-trigger')?.focus();
      return;
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    if (!open) { setOpen(true); return; }
    const items = Array.from(root.current?.querySelectorAll<HTMLButtonElement>('.styled-select-option:not([disabled])') ?? []);
    const index = items.indexOf(document.activeElement as HTMLButtonElement);
    const next = event.key === 'Home' ? 0 : event.key === 'End' ? items.length - 1
      : (index + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
    items[next]?.focus();
  }
  return <div className={`styled-select${open ? ' is-open' : ''}`} ref={root} onKeyDown={handleKeys}>
    <button type="button" className="styled-select-trigger" disabled={disabled} aria-label={ariaLabel} aria-haspopup="listbox" aria-expanded={open} aria-invalid={invalid} onClick={() => setOpen((state) => !state)}>
      <span className={!value ? 'styled-select-placeholder' : ''}>{current}</span><span className="styled-select-chevron" aria-hidden="true" />
    </button>
    {open && <div className="styled-select-menu" role="listbox" aria-label={ariaLabel}>
      {options.map((option) => <button type="button" role="option" aria-selected={option.value === value} disabled={option.disabled} className={`styled-select-option${option.value === value ? ' selected' : ''}`} key={option.value} onClick={() => { onChange(option.value); setOpen(false); root.current?.querySelector<HTMLButtonElement>('.styled-select-trigger')?.focus(); }}>{option.label}</button>)}
    </div>}
  </div>;
}

export type Passenger = {
  id: number;
  name: string;
  email: string;
  allowedModes: Mode[];
  vehicleRequired: boolean;
  maxConnections: number | null;
  maxArrivalDifferenceMinutes: number | null;
  preferredMode: Mode | null;
  stayToleranceNights: number | null;
};

export function ModeChoices({ selected, onChange }: {
  selected: Mode[];
  onChange: (modes: Mode[]) => void;
}) {
  const { language } = useI18n();
  const modeLabels: Record<string, Record<string, string>> = { es: { FERRY: 'Ferri', FLIGHT: 'Avión' }, ca: { FERRY: 'Ferri', FLIGHT: 'Avió' }, en: { FERRY: 'Ferry', FLIGHT: 'Flight' }, de: { FERRY: 'Fähre', FLIGHT: 'Flug' }, fr: { FERRY: 'Ferry', FLIGHT: 'Avion' } };
  return (
    <div className="choices">
      {modes.map(({ id, label }) => (
        <label className="choice" key={id}>
          <input type="checkbox" checked={selected.includes(id)} onChange={(event) =>
            onChange(event.target.checked ? [...selected, id] : selected.filter((mode) => mode !== id))} />
          <span className={`choice-icon choice-icon-${id.toLowerCase()}`} aria-hidden="true">{id === 'FERRY' ? '⛴' : '✈'}</span>
          <span>{modeLabels[language][id] ?? label}</span>
        </label>
      ))}
    </div>
  );
}

export function PassengerFields({ passenger, index, onChange, onRemove }: {
  passenger: Passenger;
  index: number;
  onChange: (passenger: Passenger) => void;
  onRemove: () => void;
}) {
  const { t } = useI18n();
  const number = index + 1;
  const passengerLabel = t('passengers').replace(/s$/i, '');
  return (
    <fieldset className="passenger">
      <legend>{passengerLabel} {number}</legend>
      <div className="passenger-fields">
        <label>{t('authFullName')}
          <input type="text" required maxLength={60} value={passenger.name}
            onChange={(event) => onChange({ ...passenger, name: event.target.value })} />
        </label>
        <label>{t('authEmail')}
          <input type="email" required maxLength={254} value={passenger.email}
            onChange={(event) => onChange({ ...passenger, email: event.target.value })} />
        </label>
        <fieldset className="passenger-modes">
          <legend>{t('allowedModes')}</legend>
          <ModeChoices selected={passenger.allowedModes}
            onChange={(allowedModes) => onChange({ ...passenger, allowedModes, preferredMode: allowedModes.length === modes.length ? passenger.preferredMode : null })} />
        </fieldset>
        <button type="button" className="secondary remove" aria-label={`${t('removePassenger')} ${number}`} onClick={onRemove}>
          <span aria-hidden="true" className="trash-icon">🗑</span>
          <span className="sr-only">{t('removePassenger')}</span>
        </button>
      </div>
    </fieldset>
  );
}

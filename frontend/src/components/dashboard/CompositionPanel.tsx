import { useMemo, useState } from 'react';
import { fetchCompositionHistory } from '../../api/redesign';
import { usePanelQuery } from '../../hooks/usePanelQuery';
import PanelState from '../ui/PanelState';
import DashCard from './DashCard';
import { CHART_COLORS, DASH, buttonClass, formatMoney } from './format';

const WIDTH = 600;
const HEIGHT = 220;
const OTHERS_LABEL = 'Diğerleri';

/** Stacked area of the top positions over the last 6 months; the details table is the text equivalent. */
export default function CompositionPanel({ portfolioId }: { portfolioId: number | undefined }) {
  const [mode, setMode] = useState<'value' | 'weight'>('value');
  const query = usePanelQuery(
    () => (portfolioId === undefined ? Promise.resolve(null) : fetchCompositionHistory(portfolioId, { months: 6, top: 5 })),
    [portfolioId],
  );
  const data = query.data;

  const stacked = useMemo(() => {
    if (!data || data.dates.length === 0) return null;
    // Weight mode drops any date with a missing value (never rescaled); value mode keeps every date and leaves gaps.
    const indices = data.dates
      .map((_, index) => index)
      .filter((index) => mode === 'value' || data.series.every((series) => series.values[index] != null));
    if (indices.length === 0) return null;
    const totals = indices.map((index) => data.series.reduce((sum, series) => sum + (series.values[index] ?? 0), 0));
    const scaleMax = mode === 'weight' ? 1 : Math.max(...totals, 0);
    if (scaleMax <= 0) return null;
    const x = (position: number) => (indices.length === 1 ? WIDTH / 2 : (position / (indices.length - 1)) * WIDTH);
    const y = (value: number) => HEIGHT - (value / scaleMax) * HEIGHT;
    const cumulative = indices.map(() => 0);
    const layers = data.series.flatMap((series, seriesIndex) => {
      const lower = [...cumulative];
      const present = indices.map((index) => series.values[index] != null);
      indices.forEach((index, position) => {
        const share = series.values[index];
        if (share == null) return;
        cumulative[position] += mode === 'weight' ? (totals[position] > 0 ? share / totals[position] : 0) : share;
      });
      const color = CHART_COLORS[seriesIndex % CHART_COLORS.length];
      const segments: Array<{ key: string; color: string; points: string }> = [];
      let start = 0;
      while (start < indices.length) {
        if (!present[start]) { start += 1; continue; }
        let end = start;
        while (end + 1 < indices.length && present[end + 1]) end += 1;
        if (end > start) {
          const positions = Array.from({ length: end - start + 1 }, (_, offset) => start + offset);
          const top = positions.map((position) => `${x(position)},${y(cumulative[position])}`);
          const bottom = positions.map((position) => `${x(position)},${y(lower[position])}`).reverse();
          segments.push({ key: `${series.key}-${start}`, color, points: [...top, ...bottom].join(' ') });
        }
        start = end + 1;
      }
      return segments.map((segment) => ({ ...segment, seriesKey: series.key }));
    });
    const legend = data.series.map((series, seriesIndex) => ({
      key: series.key,
      color: CHART_COLORS[seriesIndex % CHART_COLORS.length],
    }));
    return { layers, legend };
  }, [data, mode]);

  const labelFor = (key: string) => (key === 'OTHERS' ? OTHERS_LABEL : key);

  return (
    <DashCard
      title="Pozisyon dağılımının zaman içindeki değişimi"
      subtitle="Son 6 ay, en büyük 5 pozisyon ve diğerleri"
      actions={(
        <div role="group" aria-label="Gösterim türü" className="flex gap-2">
          <button type="button" aria-pressed={mode === 'value'} onClick={() => setMode('value')} className={buttonClass(mode === 'value')}>Değer</button>
          <button type="button" aria-pressed={mode === 'weight'} onClick={() => setMode('weight')} className={buttonClass(mode === 'weight')}>Ağırlık %</button>
        </div>
      )}
    >
      {portfolioId === undefined ? <PanelState state="empty" emptyMessage="Portföy seçin" /> : (
        <PanelState state={query.state} notes={data?.notes} onRetry={query.reload} label="Pozisyon dağılımı geçmişi" emptyMessage="Geçmiş dağılım verisi yok">
          {!stacked && data && data.dates.length > 0 && (
            <p className="text-xs text-text-muted">Bu gösterim için eksiksiz veri yok.</p>
          )}
          {stacked && data && (
            <>
              <svg viewBox={`0 0 ${WIDTH} ${HEIGHT}`} preserveAspectRatio="none" className="h-56 w-full" role="img" aria-label="Pozisyon dağılımının son 6 aydaki değişimi, yığılmış alan grafiği">
                {stacked.layers.map((layer) => (
                  <polygon key={layer.key} points={layer.points} fill={layer.color} fillOpacity="0.75" />
                ))}
              </svg>
              <ul className="mt-3 flex flex-wrap gap-3 text-xs">
                {stacked.legend.map((layer) => (
                  <li key={layer.key} className="flex items-center gap-1.5 text-text-primary">
                    <span aria-hidden="true" className="h-2.5 w-2.5 rounded-full" style={{ backgroundColor: layer.color }} />
                    {labelFor(layer.key)}
                  </li>
                ))}
              </ul>
              <details className="mt-3 text-xs">
                <summary className="min-h-11 cursor-pointer py-3 font-bold text-primary">Veri tablosunu göster</summary>
                <div className="overflow-x-auto">
                  <table className="w-full min-w-[480px] text-left">
                    <caption className="sr-only">Pozisyon değerleri, tarihe göre</caption>
                    <thead>
                      <tr className="text-text-muted">
                        <th scope="col" className="px-2 py-1">Tarih</th>
                        {data.series.map((series) => <th key={series.key} scope="col" className="px-2 py-1 text-right">{labelFor(series.key)}</th>)}
                      </tr>
                    </thead>
                    <tbody>
                      {data.dates.map((date, index) => (
                        <tr key={date} className="border-t border-outline-variant/15">
                          <th scope="row" className="px-2 py-1 font-data-mono">{date}</th>
                          {data.series.map((series) => (
                            <td key={series.key} className="px-2 py-1 text-right font-data-mono">
                              {series.values[index] == null ? DASH : formatMoney(series.values[index], data.currency)}
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </details>
            </>
          )}
        </PanelState>
      )}
    </DashCard>
  );
}

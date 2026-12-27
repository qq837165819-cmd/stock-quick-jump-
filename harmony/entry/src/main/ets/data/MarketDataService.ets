import { http } from '@kit.NetworkKit';

export interface MarketStock {
  code: string;
  name: string;
  industry: string;
  boards: number;
  changePct: number;
}

export interface SectorSummary {
  name: string;
  count: number;
  leaders: string[];
}

export interface MarketSnapshot {
  tradingDate: string;
  updatedAt: string;
  advancing: number | null;
  declining: number | null;
  unchanged: number | null;
  amountYi: number | null;
  limitUps: number | null;
  limitDowns: number | null;
  brokenBoards: number | null;
  maxBoards: number | null;
  sealRate: number | null;
  sectors: SectorSummary[];
  warnings: string[];
}

type JsonMap = Record<string, Object>;

const EASTMONEY_UT: string = '7eea3edcaed734bea9cbfc24409ed989';
const REFERER: string = 'https://quote.eastmoney.com/ztb/';

function asMap(value: Object | undefined): JsonMap {
  if (value === undefined || value === null) {
    return {};
  }
  return value as JsonMap;
}

function asArray(value: Object | undefined): Array<Object> {
  if (value === undefined || value === null) {
    return [];
  }
  return value as Array<Object>;
}

function str(map: JsonMap, key: string, fallback: string = ''): string {
  const value = map[key];
  return value === undefined || value === null ? fallback : String(value);
}

function num(map: JsonMap, key: string, fallback: number = 0): number {
  const value = map[key];
  if (value === undefined || value === null) {
    return fallback;
  }
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

function dateKey(date: Date): string {
  const year = date.getFullYear().toString();
  const month = (date.getMonth() + 1).toString().padStart(2, '0');
  const day = date.getDate().toString().padStart(2, '0');
  return year + month + day;
}

function dateLabel(key: string): string {
  if (key.length !== 8) {
    return key;
  }
  return key.substring(0, 4) + '-' + key.substring(4, 6) + '-' + key.substring(6, 8);
}

function clockLabel(): string {
  const now = new Date();
  return now.getHours().toString().padStart(2, '0') + ':' +
    now.getMinutes().toString().padStart(2, '0') + ':' +
    now.getSeconds().toString().padStart(2, '0');
}

async function getJson(url: string): Promise<JsonMap> {
  const request = http.createHttp();
  try {
    const response = await request.request(url, {
      method: http.RequestMethod.GET,
      connectTimeout: 9000,
      readTimeout: 12000,
      expectDataType: http.HttpDataType.STRING,
      header: {
        'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36',
        'Referer': REFERER,
        'Accept': 'application/json,text/plain,*/*'
      }
    });
    if (response.responseCode < 200 || response.responseCode >= 300) {
      throw new Error('HTTP ' + response.responseCode);
    }
    const raw = String(response.result);
    const parsed = JSON.parse(raw) as JsonMap;
    return parsed;
  } finally {
    request.destroy();
  }
}

async function fetchPool(endpoint: string, date: string): Promise<MarketStock[] | null> {
  const url = 'https://push2ex.eastmoney.com/' + endpoint +
    '?ut=' + EASTMONEY_UT + '&dpt=wz.ztzt&Pageindex=0&pagesize=200&sort=fbt:asc&date=' + date;
  try {
    const root = await getJson(url);
    const data = asMap(root['data']);
    if (data['pool'] === undefined || data['pool'] === null) {
      return null;
    }
    const rows = asArray(data['pool']);
    const stocks: MarketStock[] = [];
    for (let i = 0; i < rows.length; i++) {
      const item = asMap(rows[i]);
      const code = str(item, 'c');
      const name = str(item, 'n');
      if (code.length === 0 || name.length === 0) {
        continue;
      }
      const zttj = asMap(item['zttj']);
      let boards = num(item, 'lbc', 0);
      if (boards <= 0) {
        boards = num(zttj, 'ct', 1);
      }
      stocks.push({
        code: code,
        name: name,
        industry: str(item, 'hybk', ''),
        boards: boards,
        changePct: num(item, 'zdp', 0)
      });
    }
    return stocks;
  } catch (_) {
    return null;
  }
}

async function fetchBreadth(): Promise<{ up: number; down: number; flat: number; amount: number } | null> {
  const fs = 'm:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:0+t:81+s:2048';
  const allRows: Object[] = [];
  let page = 1;
  let total = 2147483647;
  while (allRows.length < total && page <= 70) {
    const url = 'https://push2.eastmoney.com/api/qt/clist/get?pn=' + page +
      '&pz=100&po=1&np=1&fltt=2&invt=2&fid=f3&fs=' + fs + '&fields=f12,f14,f3,f6';
    const root = await getJson(url);
    const data = asMap(root['data']);
    total = num(data, 'total', allRows.length);
    const diff = data['diff'];
    let rows: Object[] = [];
    if (Array.isArray(diff)) {
      rows = diff as Object[];
    } else if (diff !== undefined && diff !== null) {
      const objectRows = asMap(diff);
      const keys = Object.keys(objectRows);
      for (let i = 0; i < keys.length; i++) {
        rows.push(objectRows[keys[i]]);
      }
    }
    if (rows.length === 0) {
      break;
    }
    for (let i = 0; i < rows.length; i++) {
      allRows.push(rows[i]);
    }
    page++;
  }
  if (allRows.length === 0) {
    return null;
  }
  let up = 0;
  let down = 0;
  let flat = 0;
  let amount = 0;
  for (let i = 0; i < allRows.length; i++) {
    const item = asMap(allRows[i]);
    const pct = num(item, 'f3', 0);
    const name = str(item, 'f14');
    const code = str(item, 'f12');
    if (name.toUpperCase().indexOf('ST') < 0) {
      if (pct > 0.0001) {
        up++;
      } else if (pct < -0.0001) {
        down++;
      } else {
        flat++;
      }
    }
    const beijing = code.startsWith('4') || code.startsWith('8') ||
      code.startsWith('92') || code.startsWith('83') || code.startsWith('87');
    if (!beijing) {
      amount += num(item, 'f6', 0);
    }
  }
  return { up: up, down: down, flat: flat, amount: amount / 100000000 };
}

function makeSectors(stocks: MarketStock[]): SectorSummary[] {
  const groups: Map<string, MarketStock[]> = new Map<string, MarketStock[]>();
  for (let i = 0; i < stocks.length; i++) {
    const stock = stocks[i];
    if (stock.industry.length === 0 || stock.industry === '--') {
      continue;
    }
    const group = groups.get(stock.industry);
    if (group === undefined) {
      groups.set(stock.industry, [stock]);
    } else {
      group.push(stock);
    }
  }
  const result: SectorSummary[] = [];
  groups.forEach((items: MarketStock[], name: string) => {
    items.sort((a: MarketStock, b: MarketStock) => b.boards - a.boards);
    const leaders: string[] = [];
    for (let i = 0; i < Math.min(3, items.length); i++) {
      leaders.push(items[i].name + (items[i].boards > 1 ? ' ' + items[i].boards + '连板' : ''));
    }
    result.push({ name: name, count: items.length, leaders: leaders });
  });
  result.sort((a: SectorSummary, b: SectorSummary) => b.count - a.count);
  return result;
}

export class MarketDataService {
  static async load(): Promise<MarketSnapshot> {
    const warnings: string[] = [];
    let tradingDate = dateKey(new Date());
    let limitUpStocks: MarketStock[] | null = null;
    let usedFallback = false;
    const candidate = new Date();
    for (let offset = 0; offset <= 10; offset++) {
      const weekday = candidate.getDay();
      if (weekday !== 0 && weekday !== 6) {
        const pool = await fetchPool('getTopicZTPool', dateKey(candidate));
        if (pool !== null) {
          tradingDate = dateKey(candidate);
          limitUpStocks = pool;
          usedFallback = offset > 0;
          break;
        }
      }
      candidate.setDate(candidate.getDate() - 1);
    }
    if (limitUpStocks === null) {
      warnings.push('涨停池读取失败，无法确定有效交易日');
    }
    if (usedFallback) {
      warnings.push('非交易日或当日暂无数据，已回退到最近可读取交易日');
    }

    const [downStocks, brokenStocks, breadth] = await Promise.all([
      fetchPool('getTopicDTPool', tradingDate),
      fetchPool('getTopicZBPool', tradingDate),
      fetchBreadth().catch(() => null)
    ]);
    if (downStocks === null) {
      warnings.push('跌停池读取失败');
    }
    if (brokenStocks === null) {
      warnings.push('炸板池读取失败');
    }
    if (breadth === null) {
      warnings.push('全市场涨跌家数/成交额读取失败');
    }

    const upCount = limitUpStocks === null ? null : limitUpStocks.length;
    const brokenCount = brokenStocks === null ? null : brokenStocks.length;
    let sealRate: number | null = null;
    if (upCount !== null && brokenCount !== null && upCount + brokenCount > 0) {
      sealRate = upCount * 100 / (upCount + brokenCount);
    }
    let maxBoards: number | null = null;
    if (limitUpStocks !== null && limitUpStocks.length > 0) {
      maxBoards = Math.max(...limitUpStocks.map((item: MarketStock) => item.boards));
    }

    return {
      tradingDate: dateLabel(tradingDate),
      updatedAt: clockLabel(),
      advancing: breadth === null ? null : breadth.up,
      declining: breadth === null ? null : breadth.down,
      unchanged: breadth === null ? null : breadth.flat,
      amountYi: breadth === null ? null : breadth.amount,
      limitUps: upCount,
      limitDowns: downStocks === null ? null : downStocks.length,
      brokenBoards: brokenCount,
      maxBoards: maxBoards,
      sealRate: sealRate,
      sectors: makeSectors(limitUpStocks === null ? [] : limitUpStocks),
      warnings: warnings
    };
  }
}

import { http } from '@kit.NetworkKit';

export interface StockMatch {
  name: string;
  code: string;
}

type StockJson = Record<string, Object>;

function readString(row: StockJson, key: string): string {
  const value = row[key];
  return value === undefined || value === null ? '' : String(value).trim();
}

export class StockDirectoryService {
  private static directory: Map<string, string> = new Map<string, string>([
    ['中重科技', '603135'],
    ['华亚智能', '003043'],
    ['汉钟精机', '002158'],
    ['中际旭创', '300308'],
    ['深南电路', '002916'],
    ['新易盛', '300502'],
    ['胜宏科技', '300476'],
    ['东山精密', '002384'],
    ['启明星辰', '002439'],
    ['北方华创', '002371'],
    ['瑞芯微', '603893'],
    ['天齐锂业', '002466'],
    ['中矿资源', '002738'],
    ['永兴材料', '002756'],
    ['恒宝股份', '002104'],
    ['楚天龙', '003040']
  ]);
  private static loading: boolean = false;

  static async refresh(): Promise<number> {
    if (StockDirectoryService.loading) {
      return StockDirectoryService.directory.size;
    }
    StockDirectoryService.loading = true;
    const fresh: Map<string, string> = new Map<string, string>();
    const markets = 'm:0+t:6,m:0+t:80,m:1+t:2,m:1+t:23,m:2+t:81';
    try {
      const pageSize = 5000;
      for (let page = 1; page <= 3; page++) {
        const url = 'https://push2.eastmoney.com/api/qt/clist/get?pn=' + page +
          '&pz=' + pageSize + '&po=1&np=1&fltt=2&invt=2&fid=f3&fs=' + markets + '&fields=f12,f14';
        const request = http.createHttp();
        let responseText = '';
        try {
          const response = await request.request(url, {
            method: http.RequestMethod.GET,
            connectTimeout: 9000,
            readTimeout: 12000,
            expectDataType: http.HttpDataType.STRING,
            header: {
              'User-Agent': 'Mozilla/5.0 StockQuickJump',
              'Accept': 'application/json,text/plain,*/*'
            }
          });
          if (response.responseCode < 200 || response.responseCode >= 300) {
            throw new Error('HTTP ' + response.responseCode);
          }
          responseText = String(response.result);
        } finally {
          request.destroy();
        }
        const root = JSON.parse(responseText) as StockJson;
        const data = root['data'] as StockJson;
        if (data === undefined || data === null) {
          break;
        }
        const rows = data['diff'] as Array<Object>;
        if (rows === undefined || rows === null || rows.length === 0) {
          break;
        }
        for (let i = 0; i < rows.length; i++) {
          const row = rows[i] as StockJson;
          const code = readString(row, 'f12');
          const name = readString(row, 'f14');
          if (/^\d{6}$/.test(code) && name.length > 0 &&
            name !== '--' && name.indexOf('退') < 0) {
            fresh.set(name, code);
          }
        }
        const totalValue = data['total'];
        const total = totalValue === undefined ? rows.length : Number(totalValue);
        if (page * pageSize >= total || rows.length < pageSize) {
          break;
        }
      }
      if (fresh.size > 0) {
        StockDirectoryService.directory = fresh;
      }
      return StockDirectoryService.directory.size;
    } finally {
      StockDirectoryService.loading = false;
    }
  }

  static resolve(input: string): StockMatch | null {
    const value = input.replace(/\u3000/g, ' ').trim();
    const codeMatch = value.match(/(?<!\d)(\d{6})(?!\d)/);
    if (codeMatch !== null) {
      const code = codeMatch[1];
      let name = '股票 ' + code;
      StockDirectoryService.directory.forEach((itemCode: string, itemName: string) => {
        if (itemCode === code) {
          name = itemName;
        }
      });
      return { name: name, code: code };
    }
    const names = Array.from(StockDirectoryService.directory.keys());
    names.sort((a: string, b: string) => b.length - a.length);
    for (let i = 0; i < names.length; i++) {
      if (value.indexOf(names[i]) >= 0) {
        return { name: names[i], code: StockDirectoryService.directory.get(names[i]) ?? '' };
      }
    }
    return null;
  }

  static count(): number {
    return StockDirectoryService.directory.size;
  }
}

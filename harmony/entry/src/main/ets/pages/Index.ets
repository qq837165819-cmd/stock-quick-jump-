import { MarketDataService, MarketSnapshot, SectorSummary } from '../data/MarketDataService';
import { StockDirectoryService, StockMatch } from '../data/StockDirectoryService';

@Entry
@Component
struct Index {
  @State activePanel: string = '';
  @State stockInput: string = '';
  @State marketLoading: boolean = false;
  @State marketError: string = '';
  @State snapshot: MarketSnapshot | null = null;
  @State stockMatch: StockMatch | null = null;
  @State stockLookupLoading: boolean = false;
  @State stockLookupMessage: string = '';

  private async refreshMarket(): Promise<void> {
    if (this.marketLoading) {
      return;
    }
    this.marketLoading = true;
    this.marketError = '';
    try {
      this.snapshot = await MarketDataService.load();
    } catch (_) {
      this.marketError = '行情接口暂时无法访问，请检查网络后重试';
    } finally {
      this.marketLoading = false;
    }
  }

  private async lookupStock(): Promise<void> {
    if (this.stockInput.trim().length === 0 || this.stockLookupLoading) {
      this.stockLookupMessage = '先输入股票名称或六位代码';
      return;
    }
    this.stockLookupLoading = true;
    this.stockLookupMessage = '正在更新股票目录…';
    try {
      await StockDirectoryService.refresh();
      this.stockMatch = StockDirectoryService.resolve(this.stockInput);
      this.stockLookupMessage = this.stockMatch === null ?
        '未匹配到股票，请检查名称或代码' :
        '已匹配：' + this.stockMatch.name + '（' + this.stockMatch.code + '）';
    } catch (_) {
      this.stockMatch = StockDirectoryService.resolve(this.stockInput);
      this.stockLookupMessage = this.stockMatch === null ?
        '股票目录更新失败，暂未匹配到该股票' :
        '网络更新失败，使用本地基础目录匹配';
    } finally {
      this.stockLookupLoading = false;
    }
  }

  private displayCount(value: number | null): string {
    return value === null ? '--' : value.toString();
  }

  private displayAmount(value: number | null): string {
    return value === null ? '--' : value.toFixed(0) + '亿';
  }

  private displayRate(value: number | null): string {
    return value === null ? '--' : value.toFixed(1) + '%';
  }

  build() {
    Column({ space: 14 }) {
      Column({ space: 4 }) {
        Text('股票快跳')
          .fontSize(26)
          .fontWeight(FontWeight.Bold)
        Text('HarmonyOS 原生适配版 · 0.2.0')
          .fontSize(12)
          .fontColor('#888888')
      }
      .alignItems(HorizontalAlign.Start)
      .width('100%')

      Row({ space: 10 }) {
        Button('市场情绪')
          .layoutWeight(1)
          .height(44)
          .backgroundColor(this.activePanel === 'market' ? '#245BDB' : '#E8EEF9')
          .fontColor(this.activePanel === 'market' ? '#FFFFFF' : '#244477')
          .onClick(() => {
            this.activePanel = this.activePanel === 'market' ? '' : 'market';
            if (this.activePanel === 'market' && this.snapshot === null) {
              this.refreshMarket();
            }
          })
        Button('个股买卖预警')
          .layoutWeight(1)
          .height(44)
          .backgroundColor(this.activePanel === 'stock' ? '#245BDB' : '#E8EEF9')
          .fontColor(this.activePanel === 'stock' ? '#FFFFFF' : '#244477')
          .onClick(() => {
            this.activePanel = this.activePanel === 'stock' ? '' : 'stock';
          })
      }
      .width('100%')

      if (this.activePanel === 'market') {
        Column({ space: 10 }) {
          Row() {
            Text('市场情绪')
              .fontSize(19)
              .fontWeight(FontWeight.Bold)
            Blank()
            Button(this.marketLoading ? '读取中…' : '刷新')
              .height(34)
              .fontSize(13)
              .enabled(!this.marketLoading)
              .onClick(() => {
                this.refreshMarket();
              })
          }
          .width('100%')

          if (this.marketError.length > 0) {
            Text(this.marketError)
              .fontColor('#C0392B')
              .fontSize(13)
          }

          if (this.snapshot !== null) {
            Text('交易日：' + this.snapshot.tradingDate + '    更新：' + this.snapshot.updatedAt)
              .fontSize(11)
              .fontColor('#888888')
            GridRow({ columns: 3, gutter: 8 }) {
              GridCol() {
                this.metric('上涨', this.displayCount(this.snapshot.advancing))
              }
              GridCol() {
                this.metric('下跌', this.displayCount(this.snapshot.declining))
              }
              GridCol() {
                this.metric('平盘', this.displayCount(this.snapshot.unchanged))
              }
              GridCol() {
                this.metric('成交额', this.displayAmount(this.snapshot.amountYi))
              }
              GridCol() {
                this.metric('涨停', this.displayCount(this.snapshot.limitUps))
              }
              GridCol() {
                this.metric('跌停', this.displayCount(this.snapshot.limitDowns))
              }
              GridCol() {
                this.metric('炸板', this.displayCount(this.snapshot.brokenBoards))
              }
              GridCol() {
                this.metric('最高连板', this.displayCount(this.snapshot.maxBoards))
              }
              GridCol() {
                this.metric('封板率', this.displayRate(this.snapshot.sealRate))
              }
            }
            .width('100%')

            if (this.snapshot.sectors.length > 0) {
              Text('涨停行业梯队')
                .fontSize(16)
                .fontWeight(FontWeight.Bold)
                .width('100%')
              ForEach(this.snapshot.sectors.slice(0, 8), (sector: SectorSummary) => {
                Row({ space: 8 }) {
                  Text(sector.name)
                    .fontSize(13)
                    .fontWeight(FontWeight.Medium)
                    .layoutWeight(1)
                  Text(sector.count + '只')
                    .fontSize(13)
                    .fontColor('#D35400')
                  Text(sector.leaders.join('、'))
                    .fontSize(11)
                    .fontColor('#777777')
                    .layoutWeight(2)
                    .maxLines(2)
                }
                .width('100%')
                .padding({ top: 7, bottom: 7 })
                .border({ width: { bottom: 0.5 }, color: '#E5E7EB' })
              }, (sector: SectorSummary) => sector.name)
            }

            if (this.snapshot.warnings.length > 0) {
              Text('数据提示')
                .fontSize(13)
                .fontWeight(FontWeight.Bold)
                .fontColor('#B26A00')
              ForEach(this.snapshot.warnings, (warning: string) => {
                Text('• ' + warning)
                  .fontSize(11)
                  .fontColor('#A66A00')
              }, (warning: string) => warning)
            }
          } else if (!this.marketLoading && this.marketError.length === 0) {
            Text('点击刷新读取市场数据')
              .fontSize(13)
              .fontColor('#777777')
          }

          Text('数据来源：东方财富公开涨跌停池及全市场行情；公开接口可能延迟、限流或变更，不等同于 Level-2。')
            .fontSize(11)
            .fontColor('#999999')
            .width('100%')
        }
        .padding(14)
        .backgroundColor('#F5F7FA')
        .borderRadius(12)
        .width('100%')
      }

      if (this.activePanel === 'stock') {
        Column({ space: 10 }) {
          Text('个股买卖预警')
            .fontSize(19)
            .fontWeight(FontWeight.Bold)
          Row({ space: 8 }) {
            TextInput({ placeholder: '输入股票名称或六位代码', text: this.stockInput })
              .layoutWeight(1)
              .onChange((value: string) => {
                this.stockInput = value;
                this.stockMatch = null;
                this.stockLookupMessage = '';
              })
            Button(this.stockLookupLoading ? '查询中…' : '识别')
              .height(40)
              .enabled(!this.stockLookupLoading)
              .onClick(() => {
                this.lookupStock();
              })
          }
          .width('100%')
          if (this.stockLookupMessage.length > 0) {
            Text(this.stockLookupMessage)
              .fontSize(13)
              .fontColor(this.stockMatch === null ? '#A66A00' : '#16834A')
          }
          if (this.stockMatch !== null) {
            Row() {
              Text(this.stockMatch.name)
                .fontSize(17)
                .fontWeight(FontWeight.Bold)
              Blank()
              Text(this.stockMatch.code)
                .fontSize(16)
                .fontColor('#245BDB')
            }
            .width('100%')
          }
          Text('个股行情与板块数据接口尚未接入')
            .fontSize(15)
            .fontColor('#B26A00')
          Text('计划展示：当前股状态、板块前排、中军反馈、承接与回封观察、卖出风险。')
            .fontSize(13)
            .fontColor('#777777')
          Text('当前输入：' + (this.stockInput.length > 0 ? this.stockInput : '未输入'))
            .fontSize(12)
            .fontColor('#888888')
        }
        .padding(16)
        .backgroundColor('#F5F7FA')
        .borderRadius(12)
        .width('100%')
      }

      if (this.activePanel === '') {
        Text('请选择上方独立面板')
          .fontSize(14)
          .fontColor('#888888')
          .padding({ top: 24, bottom: 24 })
      }

      Text('说明：鸿蒙原生迁移进行中。跨应用悬浮窗、同花顺页面读取及后台运行能力尚未完成系统 API 验证。')
        .fontSize(12)
        .fontColor('#999999')
        .width('100%')
    }
    .padding(18)
    .width('100%')
    .height('100%')
    .backgroundColor('#FFFFFF')
  }

  @Builder
  metric(label: string, value: string) {
    Column({ space: 4 }) {
      Text(value)
        .fontSize(19)
        .fontWeight(FontWeight.Bold)
        .fontColor('#243B53')
      Text(label)
        .fontSize(11)
        .fontColor('#777777')
    }
    .padding(9)
    .width('100%')
    .backgroundColor('#FFFFFF')
    .borderRadius(8)
  }
}

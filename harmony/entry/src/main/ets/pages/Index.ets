@Entry
@Component
struct Index {
  @State activePanel: string = '';
  @State stockInput: string = '';

  build() {
    Column({ space: 14 }) {
      Column({ space: 4 }) {
        Text('股票快跳')
          .fontSize(26)
          .fontWeight(FontWeight.Bold)
        Text('HarmonyOS 原生适配版 · 0.1.0')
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
          Text('市场情绪')
            .fontSize(19)
            .fontWeight(FontWeight.Bold)
          Text('全市场统计 / 涨停、跌停、炸板 / 行业梯队')
            .fontSize(13)
            .fontColor('#666666')
          Text('行情数据接口尚未接入')
            .fontSize(15)
            .fontColor('#B26A00')
          Text('数据接入后，此面板只展示全市场和板块情绪，不显示当前选中股票。')
            .fontSize(13)
            .fontColor('#777777')
        }
        .padding(16)
        .backgroundColor('#F5F7FA')
        .borderRadius(12)
        .width('100%')
      }

      if (this.activePanel === 'stock') {
        Column({ space: 10 }) {
          Text('个股买卖预警')
            .fontSize(19)
            .fontWeight(FontWeight.Bold)
          TextInput({ placeholder: '输入股票名称或六位代码', text: this.stockInput })
            .width('100%')
            .onChange((value: string) => {
              this.stockInput = value;
            })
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

      Text('说明：此版本为原生迁移骨架，暂不具备跨应用悬浮窗、同花顺页面读取或实时行情能力。')
        .fontSize(12)
        .fontColor('#999999')
        .width('100%')
    }
    .padding(18)
    .width('100%')
    .height('100%')
    .backgroundColor('#FFFFFF')
  }
}

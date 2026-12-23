const fabric = require('@umijs/fabric');

// issue #51：stylelint ^15 对齐 @umijs/fabric 的 stylelint 15 配置。
// 此前固定 stylelint ^13 跑 15 的配置直接崩溃（node.rangeBy is not a function），与 lint:js 的 eslint 7/8 混崩同类。
//
// 告警策略（与 .eslintrc.js 一致）：存量 less 里大面积命中的格式 / 现代写法规则降为 warning——如实列出、
// 不在本单清零、新代码不应再引入；真正可能影响行为的规则保持 error：
// declaration-block-no-duplicate-properties、plugin/declaration-block-no-ignored-properties。
//
// stylelint 没有「只改 severity」的简写（{ severity } 会被当成主选项把规则关掉），所以这里把
// stylelint-config-standard@33 的主选项 / 次选项原样抄过来再追加 severity: 'warning'；
// 升级 stylelint-config-standard 时需要同步这几条。
const LEGACY_WARNING_RULES = {
  'rule-empty-line-before': ['always-multi-line', { except: ['first-nested'], ignore: ['after-comment'], severity: 'warning' }],
  'color-function-notation': ['modern', { severity: 'warning' }],
  'length-zero-no-unit': [true, { ignore: ['custom-properties'], severity: 'warning' }],
  'alpha-value-notation': [
    'percentage',
    {
      exceptProperties: ['opacity', 'fill-opacity', 'flood-opacity', 'stop-opacity', 'stroke-opacity'],
      severity: 'warning',
    },
  ],
  'font-family-name-quotes': ['always-where-recommended', { severity: 'warning' }],
  'declaration-block-no-redundant-longhand-properties': [true, { severity: 'warning' }],
  'number-max-precision': [4, { severity: 'warning' }],
  'value-keyword-case': ['lower', { ignoreProperties: ['composes'], severity: 'warning' }],
  'shorthand-property-no-redundant-values': [true, { severity: 'warning' }],
  'hue-degree-notation': ['angle', { severity: 'warning' }],
  'no-empty-source': [true, { severity: 'warning' }],
  'color-hex-length': ['short', { severity: 'warning' }],
  'media-feature-range-notation': ['context', { severity: 'warning' }],
  'no-duplicate-selectors': [true, { severity: 'warning' }],
  'declaration-empty-line-before': [
    'always',
    { except: ['after-declaration', 'first-nested'], ignore: ['after-comment', 'inside-single-line-block'], severity: 'warning' },
  ],
  'selector-not-notation': ['complex', { severity: 'warning' }],
  'property-no-vendor-prefix': [true, { severity: 'warning' }],
  'block-no-empty': [true, { severity: 'warning' }],
};

module.exports = {
  ...fabric.stylelint,
  rules: {
    ...fabric.stylelint.rules,
    ...LEGACY_WARNING_RULES,
  },
  overrides: [
    ...fabric.stylelint.overrides,
    {
      files: ['*.less', '**/*.less'],
      rules: {
        // less 内建函数（fade / fadeout / mix ...）不是 CSS 函数，stylelint 不认识
        'function-no-unknown': null,
        // less 的 @import '~@/x.less' 是合法写法，不要求 url()
        'import-notation': null,
      },
    },
  ],
};

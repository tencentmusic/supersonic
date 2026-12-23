import { parseRequestErrorTip } from '../utils';
import { PARSE_REQUEST_FAILED_TIP, PARSE_TIMEOUT_TIP } from '../../common/constants';

/**
 * issue #53：chatParse 走 axios 实例，超时 / HTTP 错误 / 网络错误都会 reject；
 * 这些失败要变成可读的「意图解析失败」文案，而不是让 parseLoading 永远为 true。
 */
describe('parseRequestErrorTip', () => {
  test('axios 0.x 超时（ECONNABORTED）→ 超时文案', () => {
    expect(
      parseRequestErrorTip({ code: 'ECONNABORTED', message: 'timeout of 120000ms exceeded' })
    ).toBe(PARSE_TIMEOUT_TIP);
  });

  test('只有 message 含 timed out 也按超时处理（axios 1.x ETIMEDOUT / 浏览器措辞）', () => {
    expect(parseRequestErrorTip({ code: 'ETIMEDOUT', message: 'Request timed out' })).toBe(
      PARSE_TIMEOUT_TIP
    );
  });

  test('HTTP 错误带状态码', () => {
    expect(parseRequestErrorTip({ response: { status: 502 }, message: 'Request failed' })).toBe(
      `${PARSE_REQUEST_FAILED_TIP}（HTTP 502）`
    );
  });

  test('网络错误与未知错误 → 通用失败文案', () => {
    expect(parseRequestErrorTip({ message: 'Network Error' })).toBe(PARSE_REQUEST_FAILED_TIP);
    expect(parseRequestErrorTip(undefined)).toBe(PARSE_REQUEST_FAILED_TIP);
  });
});

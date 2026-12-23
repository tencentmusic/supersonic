import React from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import ChatItem from '../index';
import { chatParse } from '../../../service';
import { PARSE_TIMEOUT_TIP } from '../../../common/constants';

// 只验证解析失败反馈链路：把解析阶段不渲染、且依赖 ESM 包（rehype-highlight 等）jest 无法转译的子组件替换为空实现
jest.mock('../ExpandParseTip', () => ({ __esModule: true, default: () => null }));
jest.mock('../../ChatMsg/MarkDown', () => ({ __esModule: true, default: () => null }));
jest.mock('../../Tools', () => ({ __esModule: true, default: () => null }));
jest.mock('../ExecuteItem', () => ({ __esModule: true, default: () => null }));
jest.mock('../SqlItem', () => ({ __esModule: true, default: () => null }));
jest.mock('../SimilarQuestionItem', () => ({ __esModule: true, default: () => null }));

jest.mock('../../../service', () => ({
  chatParse: jest.fn(),
  chatExecute: jest.fn(),
  queryData: jest.fn(),
  deleteQuery: jest.fn(),
  switchEntity: jest.fn(),
  getExecuteSummary: jest.fn(),
}));

const LLM_TIMEOUT_MSG =
  '大模型调用超时（模型 slow-model-for-test，单次超时 60s，HTTP 重试 3 次，第 1 轮）：InterruptedIOException: timeout。请稍后重试，或在「模型管理」调大该模型的「超时时间(秒)」后重试';

/**
 * issue #53：LLM 超时后前端永久停在「意图解析中」。
 * 修复前 sendMsg 对 chatParse 没有 try/catch/finally：axios 120s 超时 reject 后 parseLoading 永不复位。
 */
describe('ChatItem parse failure feedback (issue #53)', () => {
  beforeEach(() => {
    (chatParse as jest.Mock).mockReset();
  });

  test('chatParse reject（axios 超时）时结束转圈并展示超时提示', async () => {
    (chatParse as jest.Mock).mockRejectedValue({
      code: 'ECONNABORTED',
      message: 'timeout of 120000ms exceeded',
    });
    const { container } = render(<ChatItem msg="超音数访问次数" conversationId={1} agentId={1} />);

    // 请求挂起期间展示「意图解析中」+ loading
    expect(screen.getByText('意图解析中')).toBeInTheDocument();
    expect(container.querySelector('.ss-chat-item-loading')).not.toBeNull();

    await waitFor(() => expect(screen.getByText('意图解析失败')).toBeInTheDocument());
    expect(screen.getByText(PARSE_TIMEOUT_TIP)).toBeInTheDocument();
    // 转圈必须结束：不再渲染「意图解析中」与 loading
    expect(screen.queryByText('意图解析中')).not.toBeInTheDocument();
    expect(container.querySelector('.ss-chat-item-loading')).toBeNull();
  });

  test('chatParse reject（HTTP 5xx）时结束转圈并展示失败提示', async () => {
    (chatParse as jest.Mock).mockRejectedValue({ response: { status: 502 }, message: 'Bad Gateway' });
    render(<ChatItem msg="超音数访问次数" conversationId={1} agentId={1} />);

    await waitFor(() => expect(screen.getByText('意图解析失败')).toBeInTheDocument());
    expect(screen.getByText(/HTTP 502/)).toBeInTheDocument();
    expect(screen.queryByText('意图解析中')).not.toBeInTheDocument();
  });

  test('后端返回 FAILED + 真实 errorMsg 时原样展示原因', async () => {
    (chatParse as jest.Mock).mockResolvedValue({
      code: 200,
      data: { state: 'FAILED', errorMsg: LLM_TIMEOUT_MSG, selectedParses: [], queryId: 9 },
    });
    render(<ChatItem msg="超音数访问次数" conversationId={1} agentId={1} />);

    await waitFor(() => expect(screen.getByText('意图解析失败')).toBeInTheDocument());
    expect(screen.getByText(LLM_TIMEOUT_MSG)).toBeInTheDocument();
    expect(screen.queryByText('意图解析中')).not.toBeInTheDocument();
  });

  test('历史消息 parseState=FAILED 时直接展示失败原因，不进入执行态、不重新解析', async () => {
    render(
      <ChatItem
        msg="超音数访问次数"
        questionId={5}
        conversationId={1}
        agentId={1}
        parseInfos={[]}
        msgData={
          {
            queryId: 5,
            parseState: 'FAILED',
            parseErrorMsg: LLM_TIMEOUT_MSG,
          } as any
        }
      />
    );

    await waitFor(() => expect(screen.getByText(LLM_TIMEOUT_MSG)).toBeInTheDocument());
    expect(screen.queryByText('查询出错啦，数据库可能出现异常或者负载繁忙')).not.toBeInTheDocument();
    expect(chatParse).not.toHaveBeenCalled();
  });
});

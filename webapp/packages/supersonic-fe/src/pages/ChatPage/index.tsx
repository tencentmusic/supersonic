import { useLocation } from '@umijs/max';
import { getToken } from '@/utils/utils';
import queryString from 'query-string';
import { Chat } from 'supersonic-chat-sdk';

const ChatPage = () => {
  const location = useLocation();
  const query = queryString.parse(location.search) || {};
  const { agentId } = query;
  // 过滤 "undefined"/非法值，避免产生 /chat/undefined 之类的脏导航
  const initialAgentId =
    agentId && !Number.isNaN(+agentId) ? +agentId : undefined;

  return <Chat initialAgentId={initialAgentId} token={getToken() || ''} isDeveloper />;
};

export default ChatPage;

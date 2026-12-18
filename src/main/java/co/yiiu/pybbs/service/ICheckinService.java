package co.yiiu.pybbs.service;

import co.yiiu.pybbs.model.User;

import java.util.Map;

public interface ICheckinService {

    /** 签到状态：是否开启、今天是否已签到、今天获得的积分、连续天数、积分范围 */
    Map<String, Object> status(User user);

    /** 签到：随机增加积分。已经签到过、功能没开启会抛 ApiException */
    Map<String, Object> checkin(User user);

    /** 用积分买一张补签卡 */
    Map<String, Object> buyCard(User user);

    /** 用一张补签卡补签某一天（yyyy-MM-dd），获得和签到一样的随机积分，并重算之后的连续天数 */
    Map<String, Object> makeup(User user, String date);

    /** 后台给用户发补签卡（n 为负数表示收回），返回用户现在的张数 */
    int grantCards(Integer userId, int n);

    /** 用户持有的补签卡张数 */
    int cardsOf(Integer userId);
}

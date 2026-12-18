package co.yiiu.pybbs.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 补签卡张数（checkin_card 表，每个用户一行），增减都用一条带条件的 SQL 原子完成 */
public interface CheckinCardMapper {

    @Select("select cards from checkin_card where user_id = #{userId}")
    Integer selectCards(@Param("userId") Integer userId);

    @Update("update checkin_card set cards = cards + #{n} where user_id = #{userId}")
    int add(@Param("userId") Integer userId, @Param("n") int n);

    @Insert("insert into checkin_card (user_id, cards) values (#{userId}, #{n})")
    int insert(@Param("userId") Integer userId, @Param("n") int n);

    /** 用掉一张：有卡才扣，返回 0 表示没有卡 */
    @Update("update checkin_card set cards = cards - 1 where user_id = #{userId} and cards > 0")
    int useOne(@Param("userId") Integer userId);
}

-- ============================================================================
-- T67 / §B —— E2 面试题库（内置静态题库）建表 + 种子脚本
-- ----------------------------------------------------------------------------
-- 需求出处：`E:\Ai记忆\10-08\需求\T67-B档三件-工单.md` §B
-- 对齐依据：`E:\Ai记忆\10-08\简报\对齐-20261008-v3-WorkBuddy回复.md` §三①
--           「建议内置静态题库（不要 AI 生成）」
--
-- 执行方式（二选一）：
--   1) mysql -uroot -p123456 smart_resume < e2_interview_question.sql
--   2) Navicat / IDEA 打开本文件整段执行
--
-- 说明：
--   * 全部用 CREATE TABLE IF NOT EXISTS + INSERT ... ON DUPLICATE KEY UPDATE，
--     **可重复执行**：重跑不会清数据，也不会堆重复题；改动本文件的文案后重跑即可生效。
--   * 库 = smart_resume（6 个服务共用同一个库）。
--   * **题目全部手写**，覆盖 Java 基础 / Spring / 数据库 / 项目深挖 四个方向，共 47 题。
--     本表**不调用任何 AI 接口**，不含 API Key，不消耗任何额度
--     （项目红线："不拿付费额度跑验收/演示"）。
--   * direction / difficulty 存**英文码**，中文标签由 Java 常量类提供：
--       direction  → com.smartrecruit.common.enums.QuestionDirection
--       difficulty → com.smartrecruit.common.enums.QuestionDifficulty
--     这样做的理由与 application.status 一致：中文直接进 WHERE / GROUP BY 容易踩
--     连接层字符集的坑，而"只能是这几个值"这条约束由常量类统一收口。
--   * 本题库是**只读资料**：没有任何接口会写它，写入只经由本脚本。
--   * 字段里 answer / analysis 用 \n 表示换行（MySQL 默认 sql_mode 不启用
--     NO_BACKSLASH_ESCAPES，\n 会被解释成换行符），前端按换行分段渲染。
--
-- 【为什么不用 AI 生成题目】AI 生成要花额度，且不可复现、答辩时无法解释来源；
--   静态种子随仓库走，题目可 review、可版本控制、零成本、离线可用。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 面试题库
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `interview_question` (
  `id`         bigint       NOT NULL AUTO_INCREMENT                COMMENT '题目ID',
  `direction`  varchar(32)  NOT NULL                               COMMENT '方向码：JAVA_BASIC/SPRING/DATABASE/PROJECT，取值见 QuestionDirection',
  `difficulty` varchar(16)  NOT NULL                               COMMENT '难度码：EASY/MEDIUM/HARD，取值见 QuestionDifficulty',
  `question`   varchar(500) NOT NULL                               COMMENT '题干',
  `answer`     text         NOT NULL                               COMMENT '参考答案要点（\n 分段）',
  `analysis`   text         NULL     DEFAULT NULL                  COMMENT '解析：面试官想听什么 / 常见踩坑',
  `tags`       varchar(255) NULL     DEFAULT NULL                  COMMENT '标签，逗号分隔，供搜索与联想着用',
  `options_json`   TEXT     NULL     DEFAULT NULL                COMMENT 'T169：A/B/C/D 选项，JSON 数组；NULL=只有问答形态',
  `correct_option` CHAR(1)  NULL     DEFAULT NULL                COMMENT 'T169：正确选项 key（A/B/C/D）',
  `created_at` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`) USING BTREE,
  KEY `idx_q_direction` (`direction`) USING BTREE                   COMMENT '按方向筛选走这条',
  KEY `idx_q_difficulty` (`difficulty`) USING BTREE                 COMMENT '按难度筛选走这条',
  KEY `idx_q_dir_diff` (`direction`,`difficulty`) USING BTREE       COMMENT '方向+难度组合筛选'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='面试题库（T67 §B，内置静态种子，零 AI 额度）';

-- ----------------------------------------------------------------------------
-- 2. 种子数据：47 题
--    Java 基础 14 / Spring 13 / 数据库 11 / 项目深挖 9
-- ----------------------------------------------------------------------------
INSERT INTO `interview_question`
  (`id`,`direction`,`difficulty`,`question`,`answer`,`analysis`,`tags`) VALUES
-- ================= Java 基础 =================
(1,'JAVA_BASIC','EASY','== 和 equals() 有什么区别？',
 '== 比的是"值"本身：基本类型比数值，引用类型比地址（是不是同一个对象）。\n equals() 是 Object 的方法，默认实现就是 ==；String、Integer 等把它重写成"比内容"。\n 结论：引用类型想比内容，必须用 equals()，且重写 equals() 一定要重写 hashCode()。',
 '面试官想听的是"为什么重写 equals 必须重写 hashCode"：因为 HashMap/HashSet 先用 hashCode 定位桶、再用 equals 确认，只重写一个会导致"两个相等的对象被当成两个 key"。',
 'equals,hashCode,基础'),
(2,'JAVA_BASIC','EASY','String、StringBuilder、StringBuffer 三者的区别？',
 'String 不可变，每次拼接都会新建对象，循环里拼接会产生大量垃圾。\n StringBuilder 可变、线程不安全、性能最好，单线程拼接首选。\n StringBuffer 可变、方法上加了 synchronized，线程安全但有锁开销。\n 编译器会把简单的字面量拼接优化成 StringBuilder；但循环体里的拼接不会，仍然要手写。',
 '常见追问："String s = "a" + "b" 编译后是什么？"——常量折叠后就是 "ab"，不会创建 StringBuilder。',
 'String,StringBuilder,StringBuffer'),
(3,'JAVA_BASIC','MEDIUM','String 为什么被设计成不可变的？',
 '① 值被缓存进字符串常量池，多个引用可以安全共享，不可变是共享的前提；\n ② hashCode 可以缓存，作为 HashMap 的 key 才不会"放进去找不到"；\n ③ 线程安全，天然可以被多线程共享而无需加锁；\n ④ 安全：类名、URL、文件路径都靠它，可变会给注入留口子。\n 实现手段：final 类、private final char[]（JDK9 起是 byte[]）、不提供任何修改内部数组的方法。',
 '很多人只答"线程安全"。能答出"常量池共享"和"hashCode 可缓存"这两个设计动机，才算答到点上。',
 'String,不可变,常量池'),
(4,'JAVA_BASIC','EASY','final、finally、finalize 的区别？',
 'final 是修饰符：修饰类不可被继承、修饰方法不可被重写、修饰变量只能赋值一次。\n finally 是异常处理块，无论是否抛异常都会执行（除非 JVM 退出），用来释放资源。\n finalize 是 Object 的方法，GC 回收前可能被调用一次，已废弃（JDK9 起标记 deprecated），不要依赖它做资源清理。',
 '陷阱题：如果 try 里执行了 System.exit()，finally 不会执行；如果 finally 里有 return，会覆盖 try 里的返回值。',
 'final,finally,finalize'),
(5,'JAVA_BASIC','EASY','接口和抽象类怎么选？',
 '抽象类是"是什么"：单继承，可以有构造器、成员变量、普通方法，表达 is-a 关系，适合复用代码骨架。\n 接口是"能做什么"：多实现，成员变量默认 public static final，JDK8 起可有 default/static 方法，表达 has-a 能力。\n 选择原则：先想接口（定义能力、便于多实现），确实需要共享状态或模板方法骨架时再用抽象类。',
 'JDK8 之后接口可以有 default 方法，两者能力更接近了 —— 能主动提到这一点，说明真的用过而不是背的。',
 '接口,抽象类,面向对象'),
(6,'JAVA_BASIC','EASY','ArrayList 和 LinkedList 的区别？',
 '底层结构：ArrayList 是动态数组（连续内存），LinkedList 是双向链表。\n 随机访问：ArrayList O(1)，LinkedList O(n)。\n 中间插入删除：ArrayList 需要搬移元素 O(n)，LinkedList 只需改指针 O(1)，但定位到那个位置仍是 O(n)。\n 内存：LinkedList 每个节点多存两个指针，更占内存、缓存不友好。\n 结论：绝大多数场景用 ArrayList；只有"频繁在头部插入删除且已持有节点"才考虑 LinkedList。',
 '加分点：提到 CPU 缓存局部性（数组连续内存对缓存友好），这比背复杂度更有说服力。',
 '集合,ArrayList,LinkedList'),
(7,'JAVA_BASIC','MEDIUM','HashMap 的底层结构是怎样的？JDK8 为什么引入红黑树？',
 'JDK8 是"数组 + 链表 + 红黑树"。put 时先算 hash 定位桶：桶空则直接放；桶里是链表则尾插；链表长度 ≥ 8 且数组长度 ≥ 64 时转红黑树。\n 扩容：默认容量 16、负载因子 0.75，元素数超过阈值就翻倍扩容并重新分布。\n 引入红黑树是为了兜住哈希碰撞：恶意构造或哈希不佳时链表退化成 O(n)，红黑树保证查询最坏 O(log n)。\n 扩容时 JDK8 用"高低位链表"拆分，不再像 JDK7 那样重新计算每个元素的索引。',
 '必答"为什么是 8 和 64"：泊松分布下链表长度到 8 的概率极低（约千万分之六），设 8 是为了在"树化开销"和"抗碰撞"之间取平衡；64 是防止小数组频繁树化。',
 'HashMap,红黑树,哈希'),
(8,'JAVA_BASIC','MEDIUM','HashMap 是线程安全的吗？ConcurrentHashMap 怎么保证线程安全？',
 'HashMap 线程不安全：并发 put 可能丢数据，JDK7 扩容还可能形成环形链表导致死循环（JDK8 已修复成尾插，但仍会丢数据）。\n 替代方案：\n ① Collections.synchronizedMap / Hashtable：全程加一把大锁，吞吐差；\n ② ConcurrentHashMap（推荐）：JDK7 用分段锁 Segment；JDK8 改为 CAS + synchronized 锁单个桶头结点，锁粒度更细。\n JDK8 的 size 用 baseCount + CounterCell 分散计数，避免热点。',
 '常见坑：ConcurrentHashMap 不允许 null key/value（HashMap 允许）—— 因为并发下无法区分"没有这个 key"和"value 是 null"。',
 'ConcurrentHashMap,线程安全,并发'),
(9,'JAVA_BASIC','MEDIUM','说说 Java 的异常体系，checked 与 unchecked 有什么区别？',
 '顶层是 Throwable，分两支：Error（JVM 级严重问题，如 OOM，不该 catch）和 Exception。\n Exception 又分：\n ① checked（受检）异常：除 RuntimeException 及其子类外，编译期强制 catch 或 throws，代表"可恢复的外部故障"；\n ② unchecked（非受检）：RuntimeException 及其子类，编译期不强制，代表"程序 bug"（空指针、越界、非法参数）。\n 实践：业务校验失败抛 IllegalArgumentException（unchecked），让统一异常处理器转成业务错误码。',
 '结合本项目回答：GlobalExceptionHandler 把 IllegalArgumentException 统一转成 code=400 + 原始消息，Controller 里就不必写 try-catch。',
 '异常,checked,unchecked'),
(10,'JAVA_BASIC','MEDIUM','深拷贝和浅拷贝的区别？怎么实现深拷贝？',
 '浅拷贝：只复制对象本身，引用类型字段仍指向同一个对象，改一个另一个跟着变。\n 深拷贝：连引用指向的对象也一起复制，两份完全独立。\n 实现方式：① 重写 clone() 并逐层 clone；② 序列化再反序列化（JSON / Java 序列化）；③ 手写拷贝构造方法（最可控）。\n 注意：Object.clone() 默认是浅拷贝。',
 '追问点："DTO 转换时用浅拷贝有什么风险？"——典型是 List 字段被两边共享，一边改了另一边莫名其妙也变了。',
 '深拷贝,浅拷贝,clone'),
(11,'JAVA_BASIC','HARD','volatile 的作用和原理是什么？它能保证原子性吗？',
 '两个语义：\n ① 可见性：写 volatile 变量立即刷回主内存，读 volatile 变量每次都从主内存读，别的线程能立刻看到。\n ② 有序性：通过内存屏障禁止指令重排（写前插 StoreStore、写后插 StoreLoad 等）。\n **不保证原子性**：i++ 是"读-改-写"三步，volatile 挡不住并发交错。要原子性得用 synchronized 或 AtomicInteger 这类 CAS 类。\n 典型用法：DCL 单例里的 instance 必须加 volatile，否则可能出现"对象引用已赋值但构造还没跑完"的半初始化对象。',
 '写出 DCL 单例并解释"为什么要 volatile"，是这道题的标准满分答法。',
 'volatile,内存屏障,并发'),
(12,'JAVA_BASIC','MEDIUM','线程池的核心参数有哪些？任务是按什么流程执行的？',
 '七个核心参数：corePoolSize、maximumPoolSize、keepAliveTime、unit、workQueue、threadFactory、handler（拒绝策略）。\n 执行流程：\n ① 线程数 < corePoolSize → 直接新建核心线程跑；\n ② 否则任务进队列排队；\n ③ 队列满了且线程数 < maximumPoolSize → 新建非核心线程；\n ④ 队列满且线程数已达上限 → 触发拒绝策略（AbortPolicy 抛异常 / CallerRunsPolicy 由提交线程自己跑 / DiscardPolicy / DiscardOldestPolicy）。\n 四大拒绝策略里只有 CallerRunsPolicy 有"反压"效果。',
 '高频追问："为什么不用 Executors 快捷方法？"——newFixedThreadPool/newCachedThreadPool 用的是无界队列，任务堆积会 OOM，必须手写 ThreadPoolExecutor 显式指定队列容量。',
 '线程池,并发,面试高频'),
(13,'JAVA_BASIC','MEDIUM','JVM 运行时内存区域怎么划分？',
 '线程私有：\n ① 程序计数器：当前字节码行号；\n ② 虚拟机栈：每个方法一个栈帧（局部变量表、操作数栈等）；\n ③ 本地方法栈：给 native 方法用。\n 线程共享：\n ④ 堆：对象实例，GC 的主战场，分新生代（Eden + 两个 Survivor）和老年代；\n ⑤ 方法区（JDK8 起由元空间 MetaSpace 实现，用本地内存）：类元信息、常量、静态变量。\n 另外还有直接内存（NIO DirectByteBuffer），不归 JVM 管但会被 OOM 报出来。',
 '能同时说出"JDK8 用元空间替换永久代、且元空间在本地内存"是加分项。',
 'JVM,内存区域,元空间'),
(14,'JAVA_BASIC','MEDIUM','什么是类加载的双亲委派机制？为什么要这么设计？',
 '流程：类加载器收到加载请求，先委派给父加载器，父加载器加载不了（自己搜索范围内没有）才由子加载器加载。\n 层级：Bootstrap（rt.jar/核心类）→ Extension/Platform → Application（classpath）→ 自定义。\n 好处：\n ① 安全：用户自己写的 java.lang.String 永远不会被加载，核心类库被保护；\n ② 避免重复：同一个类只会被加载一次。\n 打破场景：SPI（JDBC 的 DriverManager 用线程上下文类加载器）、OSGi、热部署。',
 'JDBC 为什么需要打破双亲委派（DriverManager 在 rt.jar 里，但实现类在 classpath）是常见追问。',
 '类加载,双亲委派,SPI'),
-- ================= Spring =================
(15,'SPRING','EASY','Spring 的 IoC 和 DI 分别是什么？',
 'IoC（控制反转）是一种设计思想：对象的创建与依赖关系的装配交给容器，而不是在代码里 new。\n DI（依赖注入）是 IoC 的具体实现方式：容器把依赖"注入"进对象，注入方式有构造器注入、setter 注入、字段注入。\n 好处：解耦、便于替换实现、便于单元测试（可以注入 mock）。\n 实践推荐：**优先构造器注入**（依赖不可变、非空、便于测试），Spring 官方也推荐；字段注入写法最省事但不便于测试。',
 '结合本项目："match-service 里统一用 @RequiredArgsConstructor + final 字段，就是构造器注入"。',
 'IoC,DI,依赖注入'),
(16,'SPRING','MEDIUM','Spring Bean 的生命周期是怎样的？',
 '① 实例化（反射调构造器）；\n ② 属性填充（依赖注入）；\n ③ 执行 Aware 系列回调（BeanNameAware、BeanFactoryAware、ApplicationContextAware）；\n ④ BeanPostProcessor 的 postProcessBeforeInitialization；\n ⑤ 初始化：@PostConstruct → InitializingBean.afterPropertiesSet → init-method；\n ⑥ BeanPostProcessor 的 postProcessAfterInitialization（AOP 代理通常在这里生成）；\n ⑦ 使用；\n ⑧ 销毁：@PreDestroy → DisposableBean.destroy → destroy-method。',
 '关键点：AOP 代理是在第 ⑥ 步生成的 —— 所以"为什么 @Transactional 加在 private 方法上不生效"，一半答案在这里。',
 'Bean生命周期,AOP,BeanPostProcessor'),
(17,'SPRING','HARD','Spring 是怎么解决循环依赖的？三级缓存分别存什么？',
 '三级缓存：\n ① singletonObjects（一级）：完全初始化好的成品 Bean；\n ② earlySingletonObjects（二级）：提前暴露的半成品（已实例化、未填充属性）；\n ③ singletonFactories（三级）：ObjectFactory，用于在需要时生成早期引用（如果有 AOP，这里返回的是代理对象）。\n 流程：A 实例化后把 A 的 ObjectFactory 放进三级缓存 → 填充属性时发现要 B → 创建 B → B 填充属性要 A → 从三级缓存拿到 A 的早期引用（必要时提前生成代理），放入二级缓存并删掉三级缓存 → B 完成后 A 继续填充，最终 A、B 都成为一级缓存里的成品。',
 '两个必答边界：\n ① **只能解决单例 Bean 的字段/ setter 循环依赖**，构造器注入的循环依赖解决不了（实例化阶段就卡死了）；\n ② Spring Boot 2.6+ 默认禁止循环依赖，应该重构代码而不是依赖这个机制。',
 '循环依赖,三级缓存,面试高频'),
(18,'SPRING','MEDIUM','@Autowired 和 @Resource 有什么区别？',
 '来源：@Autowired 是 Spring 的注解；@Resource 是 JSR-250 规范（JDK 自带标准，Spring 支持）。\n 匹配方式：@Autowired 默认 **按类型** 注入，类型有多个时再配合 @Qualifier 按名字；@Resource 默认 **按名字** 注入，名字找不到才退化成按类型。\n 属性：@Autowired 有 required 属性（可设为 false 允许为空）；@Resource 没有。\n 实践：两者的功能有重叠，团队里保持统一即可，别混用。',
 '如果答"@Resource 性能更好"是错的 —— 两者最终都走同一套依赖解析流程，差别只在匹配策略。',
 'Autowired,Resource,注入'),
(19,'SPRING','MEDIUM','Spring AOP 的实现原理是什么？JDK 动态代理和 CGLIB 有什么区别？',
 'AOP 基于动态代理，在目标方法前后织入增强逻辑（@Before/@After/@Around）。\n 两种代理：\n ① JDK 动态代理：基于接口，要求目标类**实现了接口**，生成的是实现同一接口的代理对象（Proxy + InvocationHandler）；\n ② CGLIB：基于继承，生成目标类的**子类**并重写方法，所以 final 类/final 方法/private 方法代理不了。\n Spring Boot 2.x 起默认使用 CGLIB（spring.aop.proxy-target-class=true），这样不实现接口的类也能被代理。',
 '必答边界："所以 @Transactional 加在 private 方法上不生效 —— CGLIB 重写不了 private 方法。"这一句能把 AOP 和事务两条线串起来。',
 'AOP,动态代理,CGLIB'),
(20,'SPRING','HARD','@Transactional 在哪些情况下会失效？',
 '① 方法不是 public（CGLIB/JDK 代理都拦不到 private / protected / 包级方法）；\n ② **同类内部方法自调用**（this.xxx() 走的是原始对象，不经过代理）—— 最常见；\n ③ 类没有被 Spring 管理（new 出来的对象）；\n ④ 异常被自己 catch 掉了没往外抛；\n ⑤ **抛的是 checked 异常**：默认只对 RuntimeException / Error 回滚，受检异常必须显式写 @Transactional(rollbackFor = Exception.class)；\n ⑥ 数据库引擎不支持事务（MyISAM）；\n ⑦ 传播行为设成了 NOT_SUPPORTED / NEVER；\n ⑧ 多数据源/多线程场景下事务不在同一连接上。',
 '自查口诀："公（public）、直（直接调用外部方法）、抛（异常往外抛）、类（类被 Spring 管）"。',
 '事务,Transactional,失效场景'),
(21,'SPRING','MEDIUM','Spring 事务的传播行为有哪些？常用的是哪几个？',
 '共 7 种：\n REQUIRED（默认）：有事务就加入，没有就新建；\n REQUIRES_NEW：总是新建事务，把外层事务挂起（两个事务互不影响）；\n SUPPORTS：有就加入，没有就以非事务方式跑；\n NOT_SUPPORTED：以非事务方式跑，挂起外部事务；\n MANDATORY：必须在事务中，否则抛异常；\n NEVER：必须不在事务中，否则抛异常；\n NESTED：嵌套事务（基于 savepoint，回滚只影响内层，不完全等价于 REQUIRES_NEW）。\n 实际项目里 90% 用 REQUIRED，少数"日志/流水必须落库，不能跟着业务回滚"的场景用 REQUIRES_NEW。',
 '重点区分 REQUIRES_NEW 和 NESTED：前者是两条独立事务（内层提交后外层回滚也不影响内层），后者靠 savepoint，外层回滚会把内层一起带走。',
 '事务,传播行为,REQUIRES_NEW'),
(22,'SPRING','MEDIUM','Spring Bean 有哪些作用域？单例 Bean 是线程安全的吗？',
 '作用域：singleton（默认，容器内一个实例）、prototype（每次获取都新建）、request、session、application、websocket。\n **单例 Bean 本身不等于线程安全**：Spring 只保证"只有一个实例"，不保证这个实例的字段被并发访问时是安全的。\n 结论：只要 Bean 是**无状态的**（没有可变成员变量），就是线程安全的 —— 这也是为什么 Service 层都写成无状态的。一旦在单例 Bean 里塞了可变成员变量（比如把请求参数存成字段），就会有并发问题。',
 '能举出反例最有力："如果在 Controller/Service 上写一个 private Long currentUserId 字段并赋值，并发就会串号。"',
 'Bean作用域,单例,线程安全'),
(23,'SPRING','MEDIUM','Spring Boot 自动配置的原理是什么？',
 '入口是 @SpringBootApplication 里的 @EnableAutoConfiguration。\n 它通过 @Import(AutoConfigurationImportSelector) 去读所有 jar 包里的\n META-INF/spring.factories（Spring Boot 2.7 起改读 META-INF/spring/\n org.springframework.boot.autoconfigure.AutoConfiguration.imports）拿到候选配置类清单。\n 然后逐个用 **条件注解** 过滤：@ConditionalOnClass（类路径有才生效）、\n @ConditionalOnMissingBean（用户没自己定义才生效）、@ConditionalOnProperty 等，\n 最终只有满足条件的配置类才会被注册。\n 好处：约定优于配置，同时"用户自定义优先于自动配置"。',
 '能说出"自动配置类在什么时候被排除（exclude 属性）"更完整，例如本项目网关 exclude 了 DataSourceAutoConfiguration。',
 'SpringBoot,自动配置,条件注解'),
(24,'SPRING','EASY','@SpringBootApplication 由哪几个注解组成？',
 '它是三合一：\n ① @SpringBootConfiguration（本质是 @Configuration，声明这是配置类）；\n ② @EnableAutoConfiguration（开启自动配置）；\n ③ @ComponentScan（扫描当前包及子包的 @Component/@Service/@Controller 等）。\n 注意：默认只扫描**启动类所在包及其子包**，所以启动类要放在最外层包 —— 本项目用 scanBasePackages 显式加上了 com.smartrecruit.common，就是为了让公共模块里的全局异常处理器被扫到。',
 '能结合自己的项目解释"为什么加了 scanBasePackages"是很强的落地证据。',
 'SpringBoot,注解,启动类'),
(25,'SPRING','MEDIUM','Nacos 在微服务里承担什么角色？注册中心和配置中心分别做什么？',
 '① 注册中心：服务启动时把自己的 IP:端口 注册到 Nacos；消费者按服务名拉取实例列表（服务发现），并用心跳做健康检查，实例下线会被摘除。\n ② 配置中心：把配置集中管理，支持按 dataId + group 拉取、动态刷新（@RefreshScope），不用改一处重启一片。\n 本项目的用法：每个服务在 application.yaml 里配 nacos.discovery.server-addr，Feign 用服务名（lb://）调用；\n 网关用 lb://match-service 这类地址转发。\n 一个重要注意点：注册时广播的 **IP** 必须和监听地址一致 —— 本项目为了只监听回环，把 server.address 和 nacos.discovery.ip 成对改成了 127.0.0.1，只改一个会导致网关/Feign 全部 503。',
 '能讲出"只改监听地址不改注册 IP 会 503"这个坑，比背概念更有价值。',
 'Nacos,注册中心,配置中心'),
(26,'SPRING','MEDIUM','OpenFeign 的调用原理是什么？它怎么把 HTTP 调用伪装成方法调用？',
 '核心是 **动态代理 + 契约解析**：\n ① 启动时扫描 @FeignClient 接口，为每个接口生成 JDK 动态代理；\n ② 调用接口方法时，代理根据方法上的 @GetMapping/@PostMapping 等注解拼出 HTTP 请求（这就是 Contract 契约解析）；\n ③ 用负载均衡器（Spring Cloud LoadBalancer）把服务名解析成真实实例地址；\n ④ 通过 HTTP 客户端发出请求，把响应反序列化成方法返回值。\n 本项目相关：resume-service 的归属校验依赖 Authorization 头，而 match-service 调简历时**没有一行显式传 token** —— 是靠 FeignAuthPropagationInterceptor 从当前请求上下文里透传的。',
 '这是本项目一个真实的隐式依赖：改 resume-service 的鉴权或改 Feign 拦截器，必须同步评估 match-service 所有读简历的端点。能主动说出来很加分。',
 'Feign,动态代理,服务调用'),
(27,'SPRING','EASY','Spring Cloud Gateway 在项目里起什么作用？',
 '它是整个系统的**统一入口**，主要做四件事：\n ① 路由：按路径谓词把请求转发给对应服务（本项目 7 条显式路由，如 /api/match/** → lb://match-service）；\n ② 跨域：CorsConfig 统一处理 CORS，后端服务不必各自配；\n ③ 鉴权前置：可以在网关层做统一的 token 校验（本项目部分鉴权放在各服务内部）；\n ④ 收敛暴露面：把 discovery.locator.enabled 关掉后，/<服务名>/** 这种"直达后端"的通道就不存在了，只能走业务路由。\n 技术栈注意：Gateway 是 WebFlux 响应式的，和 Spring MVC 的 Servlet 栈不能混用。',
 '本项目 T51 的加固点：discovery.locator 由 true 改成 false —— 因为开着时任何人都能 /user-service/internal/ai/chat 直达后端。',
 'Gateway,网关,路由,暴露面'),
-- ================= 数据库 =================
(28,'DATABASE','MEDIUM','MySQL 索引的底层数据结构是什么？为什么用 B+ 树而不是 B 树或哈希？',
 'InnoDB 用 **B+ 树**。特点：非叶子节点只存键、不存数据，所有数据都在叶子节点，且叶子节点用双向链表串起来。\n 为什么不用 B 树：B 树非叶子节点也存数据，单页能放的键更少，树更高，磁盘 IO 次数更多；且范围查询要中序遍历，不如链表高效。\n 为什么不用哈希：哈希只支持等值查询，不支持范围查询和排序，也无法利用最左前缀。\n 为什么不用红黑树/二叉树：数据量大时树太高，磁盘 IO 次数多 —— 树高就是 IO 次数。\n 三个好处：树矮（一般 3~4 层）、范围查询快（叶子链表）、磁盘预读友好（一页 16KB 读一批键）。',
 '答"一次查询几次 IO"是最有说服力的：3 层 B+ 树 ≈ 最多 3 次磁盘 IO，能索引约 2000 万行。',
 '索引,B+树,数据结构'),
(29,'DATABASE','MEDIUM','聚簇索引和非聚簇索引有什么区别？什么是回表？',
 '聚簇索引（InnoDB 主键索引）：叶子节点直接存**整行数据**，一张表只有一个。\n 非聚簇索引（二级索引/辅助索引）：叶子节点存的是**主键值**，不是整行。\n 回表：用二级索引查到主键后，再拿主键去聚簇索引里查一次完整行 —— 这次额外的查询就叫回表。\n 减少回表的办法：**覆盖索引**，即查询的列全部包含在索引里（例如 key (user_id, status) 时 SELECT status ... WHERE user_id=? 就不需要回表）。\n 另一个相关概念：InnoDB 要求必须有主键，没有就选唯一非空索引，再没有就隐式生成 6 字节 rowid。',
 '本项目可直接举例子：interview_question 上建的 idx_q_dir_diff(direction, difficulty) 就是为了让"按方向+难度筛选"尽量走覆盖索引。',
 '聚簇索引,回表,覆盖索引'),
(30,'DATABASE','MEDIUM','什么是最左前缀原则？哪些情况会导致索引失效？',
 '联合索引 (a,b,c) 相当于建了 (a)、(a,b)、(a,b,c) 三个索引 —— 查询条件必须**从最左列开始且连续**才能用上索引。\n 常见失效场景：\n ① 对索引列做运算或函数（WHERE YEAR(created_at)=2026、WHERE id+1=10）；\n ② 隐式类型转换（user_id 是 bigint，却传字符串 "5"）；\n ③ LIKE 以 % 开头（"%张"）；\n ④ OR 连接的条件里有一侧没索引；\n ⑤ 使用了 != 、NOT IN、IS NOT NULL（视数据分布，可能全表扫描更快）；\n ⑥ 违反最左前缀（跳过了 a 直接查 b）。\n 排查手段：EXPLAIN 看 type（range/ref/index/all）和 key 是否命中。',
 '加分点：说清"失效"不是绝对的 —— 优化器会按**选择性**做成本估算，条件命中大量数据时主动放弃索引走全表扫描反而是对的。',
 '索引失效,最左前缀,EXPLAIN'),
(31,'DATABASE','EASY','事务的 ACID 分别是什么？',
 'A 原子性（Atomicity）：事务里的操作要么全成功、要么全失败，靠 **undo log** 回滚。\n C 一致性（Consistency）：事务前后数据都满足业务约束，是最终目的，靠 A/I/D 共同保证。\n I 隔离性（Isolation）：并发事务之间互不干扰，靠 **锁 + MVCC** 实现。\n D 持久性（Durability）：提交后即使宕机也不丢，靠 **redo log**（WAL：先写日志再写数据页）。\n 记忆锚点：A→undo log，D→redo log，I→锁和 MVCC。',
 '很多人把 C 说成"靠 AID 保证"却说不清 C 本身 —— 其实 C 是"结果"，A/I/D 是"手段"，这个层次关系要讲对。',
 '事务,ACID,undo,redo'),
(32,'DATABASE','MEDIUM','MySQL 的事务隔离级别有哪几种？默认是哪个？',
 '四种（从低到高）：\n ① 读未提交 READ UNCOMMITTED：能读到别人未提交的数据 → 脏读；\n ② 读已提交 READ COMMITTED：只读已提交的 → 解决脏读，但同一事务内两次读可能不一样（不可重复读）；\n ③ 可重复读 REPEATABLE READ：**MySQL 默认**，同一事务内多次读结果一致，并用 Next-Key Lock 很大程度避免幻读；\n ④ 串行化 SERIALIZABLE：加读锁，彻底串行，性能最差。\n 顺带：Oracle / PostgreSQL 的默认是 READ COMMITTED，所以把 MySQL 应用迁过去时要注意行为差异。',
 '必答"MySQL 的 RR 和标准 SQL 的 RR 不一样"：MySQL 在 RR 下还额外用间隙锁抑制了大部分幻读。',
 '隔离级别,可重复读,幻读'),
(33,'DATABASE','HARD','MVCC 的实现原理是什么？',
 'MVCC（多版本并发控制）让"读"不加锁，靠**版本链 + ReadView** 实现。\n ① 每行有隐藏列：DB_TRX_ID（最后修改它的事务 id）、DB_ROLL_PTR（指向 undo log 里的旧版本）。旧版本串成一条版本链。\n ② 每个事务第一次快照读时生成一个 ReadView，里面记着：当前活跃（未提交）事务 id 列表、最小活跃 id、下一个待分配 id。\n ③ 沿版本链从新到旧找第一个"可见"的版本：\n    · 若该版本 trx_id < 最小活跃 id → 已提交，可见；\n    · 若 trx_id >= 下一个待分配 id → 是之后才开的事务，不可见；\n    · 若在活跃列表里 → 未提交，不可见。\n ④ RC 与 RR 的区别就在 ReadView 的生成时机：RC 每次快照读都重新生成，RR 只在第一次生成并复用。',
 '能讲出"RC 和 RR 的差别就是 ReadView 生成时机"这一句，说明是真的理解了而不是背的。',
 'MVCC,ReadView,版本链'),
(34,'DATABASE','MEDIUM','脏读、不可重复读、幻读分别是什么？怎么解决？',
 '脏读：读到了另一个事务**未提交**的数据 —— 用"读已提交"解决。\n 不可重复读：同一事务内两次读**同一行**，结果不同（因为别的事务改了并提交）—— 用"可重复读"（MVCC 快照）解决。\n 幻读：同一事务内两次执行**同样的范围查询**，第二次多出了别的事务新插入的"行" —— MySQL 在 RR 下用 **间隙锁/Next-Key Lock** 抑制。\n 三者的区别：脏读是读未提交，不可重复读针对单行 UPDATE，幻读针对范围 INSERT。',
 '经典追问："不可重复读和幻读的本质区别？"——前者是"值变了"，后者是"行数变了"。',
 '脏读,不可重复读,幻读'),
(35,'DATABASE','EASY','InnoDB 和 MyISAM 有什么区别？为什么现在默认用 InnoDB？',
 '① 事务：InnoDB 支持事务，MyISAM 不支持；\n ② 锁粒度：InnoDB 是行级锁，MyISAM 是表级锁（写会阻塞所有读）；\n ③ 外键：InnoDB 支持外键，MyISAM 不支持；\n ④ 崩溃恢复：InnoDB 有 redo log，宕机可恢复；MyISAM 容易表损坏；\n ⑤ 索引：InnoDB 是聚簇索引（叶子存整行），MyISAM 是非聚簇（叶子存行地址）；\n ⑥ 其他：InnoDB 支持 MVCC 和全文索引（5.6+），MyISAM 的 count(*) 更快（有专门计数器）。\n MySQL 5.5 起 InnoDB 成为默认引擎。',
 '本项目里所有涉及"要么全成功要么全失败"的表（application / interview_story / notification）都必须是 InnoDB，这也是建表脚本里 ENGINE=InnoDB 的原因。',
 'InnoDB,MyISAM,存储引擎'),
(36,'DATABASE','MEDIUM','乐观锁和悲观锁分别是什么？各自适合什么场景？',
 '悲观锁：假设一定会冲突，先加锁再操作（SELECT ... FOR UPDATE、synchronized）。适合**写多读少、冲突频繁**的场景。\n 乐观锁：假设一般不冲突，提交时再校验（版本号 version 或时间戳 CAS）。适合**读多写少、冲突少**的场景，典型实现是\n UPDATE ... SET version = version + 1 WHERE id = ? AND version = ?，判断影响行数是否为 1。\n 权衡：悲观锁简单但并发差、还可能死锁；乐观锁无锁读、并发好，但失败要重试，冲突多时重试成本高。',
 '追问："乐观锁失败后怎么办？"——一般重试有限次；如果业务要求强一致且冲突多，就该换悲观锁或改设计，而不是无限重试。',
 '乐观锁,悲观锁,版本号'),
(37,'DATABASE','MEDIUM','发现一条慢 SQL，你会怎么排查和优化？',
 '排查：\n ① 开慢查询日志（slow_query_log + long_query_time）或用 show processlist 看当前卡住的语句；\n ② 对目标 SQL 执行 **EXPLAIN**（MySQL 8 可用 EXPLAIN ANALYZE），重点看 type、key、rows、Extra（出现 Using filesort / Using temporary 要警惕）。\n 优化手段：\n ① 建/改索引（联合索引注意最左前缀，尽量做覆盖索引避免回表）；\n ② 避免 SELECT *、避免在 WHERE 里对列做函数运算；\n ③ 大偏移量分页改用"游标分页"（WHERE id > 上一页最大 id LIMIT n），别用 LIMIT 100000, 20；\n ④ 拆大事务、减少锁持有时间；\n ⑤ 数据量真的很大时再考虑分区/归档/读写分离/缓存。',
 '最有说服力的是"先看执行计划再动手改，改完再 EXPLAIN 对比"——而不是上来就说"加索引"。加分：指认 LIMIT 深分页这个具体坑。',
 '慢查询,EXPLAIN,SQL优化'),
(38,'DATABASE','HARD','MySQL 在可重复读隔离级别下能完全避免幻读吗？',
 '**不能完全避免，只能说"大部分场景避免了"**。两个例外：\n ① **当前读**（SELECT ... FOR UPDATE / LOCK IN SHARE MODE、UPDATE、DELETE）才会加 Next-Key Lock 抑制幻读；普通的**快照读**（不带锁的 SELECT）只靠 MVCC 读历史版本，新插入的行本来就"看不到"，所以不是它避免的，而是根本读不到。\n ② 如果先做快照读、再被别的事务插入了新行、然后本事务执行当前读（UPDATE），就可能出现"更新到了一条自己快照里看不到的行"的表象 —— 这时快照读与当前读的结果不一致，看起来像幻读。\n 彻底避免要靠 SERIALIZABLE，或者业务上自己加唯一约束兜底。',
 '这题答"能完全避免"是错的。能把"快照读 vs 当前读"这条线讲清楚，是这题的满分点。',
 '幻读,Next-Key Lock,当前读,快照读'),
-- ================= 项目深挖 =================
(39,'PROJECT','MEDIUM','介绍一下你毕设的整体架构，为什么用微服务而不是单体？',
 '整体是"采集端 + 后端微服务 + 前端"三块：\n ① 采集端：独立 Python 服务，负责抓岗位数据并落库；\n ② 后端：Spring Cloud Alibaba 微服务，网关（Gateway，8080）+ 六个业务/支撑服务（user 8081、resume 8082、job 8083、match 8084、admin 8085 等），服务注册与配置用 Nacos；\n ③ 前端：Vue 3 + Element Plus，通过网关统一访问后端。\n 为什么用微服务：本项目的核心链路是"岗位 → 简历 → 匹配打分 → 投递跟进"，按领域边界切成用户/简历/岗位/匹配四块，职责清晰；匹配模块改动频繁、计算密集，单独部署便于隔离；也符合课程的微服务技术栈要求。\n 但要如实说代价：多了服务注册、跨服务调用、分布式鉴权（token 要在服务间透传）等复杂度和故障点 —— 单体在这个规模下其实也够用。',
 '面试官最想听的是"你知道代价"。只吹微服务好而不提复杂度，会被追问到答不上来。',
 '架构,微服务,SpringCloud'),
(40,'PROJECT','MEDIUM','网关在你项目里具体承担了什么？',
 '① 统一入口与路由：前端只认 8080，网关按路径把请求分发到对应服务（/api/user/** → user-service，/api/match/** → match-service 等）；\n ② 统一跨域：CorsConfig 集中处理，业务服务不各自配；\n ③ **收敛暴露面**：关掉 discovery.locator.enabled 后，/<服务名>/** 这种"直达后端"的通道被去掉，只能走显式业务路由；\n ④ 只监听回环地址（127.0.0.1），局域网不能绕过网关直连服务。\n 一个真实细节：注册到 Nacos 的 IP 必须和监听地址成对配置，只改一个会导致网关转发 503。',
 '能说出"暴露面收敛"和"监听地址与注册 IP 必须成对改"，说明踩过真坑。',
 '网关,路由,暴露面'),
(41,'PROJECT','MEDIUM','你的岗位数据是怎么采集的？怎么保证不把脏数据写进库？',
 '采集端是一个独立的 Python 服务：按关键词与城市组合，定时多轮抓取岗位列表与详情，清洗后写进 job 表。\n 保证数据质量的做法：\n ① 抓取时字段做非空与格式校验，薪资/经验/学历统一归一化成可比较的格式（匹配算法依赖这个格式）；\n ② 按业务唯一键（岗位来源 + 来源 id 或 公司+岗位标题+城市）做 upsert，重复抓取不产生重复行；\n ③ 采集与业务解耦：采集端只写库，Java 侧只读，互不影响；采集端的写权限只对本机开放。\n 局限（如实说）：目前是规则清洗 + 人工抽检，没有做复杂的去重与语义归一。',
 '如果被问"为什么不用消息队列"，可以答："当前数据量（每轮几百条）和实时性要求（每日多轮）用不到 MQ，引入只会多一个要维护的中间件。"',
 '数据采集,爬虫,数据质量'),
(42,'PROJECT','MEDIUM','你的匹配算法是怎么设计的？五维权重是怎么定的？',
 '匹配分 = 技能匹配 40 + 城市 20 + 薪资 20 + 经验 10 + 学历 10，总分 100，再按分数划五档。\n 为什么是这五个维度：它们是从"简历里能稳定拿到的字段"倒推出来的 —— 技能来自简历技能标签与岗位技能要求，城市/薪资/经验/学历简历和岗位两边都有结构化字段，可算、可解释。\n 技能维度不是简单字符串相等：建了一张技能关系表（skill_relation）表示技能之间的包含/相近关系（例如 Spring Boot 对 Java 是"包含"，Vue 对前端是"相近"），匹配时按关系强度给分，避免"会 Spring Cloud 但不写 Java 就算不匹配"这种误判。\n 可解释性：每个维度都产出"得分 + 差距说明"，前端能逐条展示为什么是 78 分而不是 90 分。',
 '关键加分点："可解释"是设计目标之一，而不是只给一个黑盒分数。可以说：分数必须能被逐维度拆开，否则用户不信、答辩也讲不清。',
 '匹配算法,权重,可解释'),
(43,'PROJECT','MEDIUM','微服务之间是怎么通信的？为什么用 Feign 而不是 RestTemplate？',
 '用 OpenFeign：声明一个接口 + 注解，就能像调本地方法一样调远程服务，底层自动做服务名解析（Spring Cloud LoadBalancer）和 HTTP 编解码。\n 相比 RestTemplate 的好处：\n ① 代码是声明式的，没有手写 URL 拼接和参数拼装；\n ② 天生与服务发现集成，直接写服务名而不是 IP；\n ③ 便于统一加拦截器（本项目就用 FeignAuthPropagationInterceptor 统一透传 Authorization 头）。\n 一个必须知道的隐式依赖：**归属校验的权威在 resume-service，而 match-service 里没有一行显式传 token，靠的正是那个拦截器从当前请求上下文透传** —— 所以改 resume-service 的鉴权，必须同步评估 match-service 所有读简历的端点。',
 '把这个"隐式依赖"讲出来，是这道题能拉开差距的地方：它证明你读过链路而不是只读了单个类。',
 'Feign,服务调用,拦截器'),
(44,'PROJECT','MEDIUM','你项目的鉴权是怎么做的？JWT 是怎么在服务间传递的？',
 '登录成功后 user-service 签发 JWT（含 userId、role），前端存下来，之后每个请求带 Authorization: Bearer <token>。\n 校验分两层：\n ① 网关/Filter 层：对部分前缀（如 /api/admin/**）直接返回真 HTTP 401/403；\n ② 各 Controller 层：自己解析 token 拿 userId，未登录返回"HTTP 200 + 业务码 401"。\n 为什么会有两种口径：历史演进留下的，前端拦截器因此必须同时看 HTTP 状态码和响应体 code，少看一个就会漏掉一半。\n 服务间传递：match-service 调 resume-service 时，token 由 Feign 拦截器从当前请求上下文自动透传，resume-service 再据此判断"你是不是这份简历的主人"。\n 归属判定的原则：**身份一律以 token 为准，绝不接受请求体里传来的 userId**。',
 '能说出"两种鉴权口径导致前端必须双判据"这个真实坑，非常有说服力。',
 'JWT,鉴权,透传,越权'),
(45,'PROJECT','HARD','你的简历解析是怎么实现的？用了 AI 吗？如果 AI 不可用会怎样？',
 '（如实回答，这题最忌吹牛）分两部分：\n ① 结构化解析：上传的简历按格式抽取姓名、期望城市、期望薪资、技能、经历等字段，落成多张表（resume / resume_education / resume_work_experience / resume_skill）；\n ② 文本增强部分曾经用硬编码的 mock 实现占位，**尚未真正接入解析模型** —— 这是项目已知的缺口，不能含糊过去。\n AI 相关的功能（匹配理由/面试建议、STAR 草稿）走的是"规则内核 + AI 增强"的双通道设计：\n · AI 不可用（没填 Key、免费额度用完、服务超时）时，**接口不报错**，返回 aiAvailable=false + 原因，同时用规则内核把结论填上，页面其余部分照常展示；\n · 规则内核不联网、不消耗额度、不会失败，所以"没 Key 也能完整演示"这条设计目标才真正成立。',
 '面试官最反感把 mock 说成已实现。主动指出"这块还是占位、缺口在哪、打算怎么补"，反而是可信度的来源。',
 '简历解析,AI降级,缺口'),
(46,'PROJECT','MEDIUM','项目里遇到的最大技术难点是什么？你是怎么解决的？',
 '（回答模板：现象 → 定位过程 → 根因 → 修法 → 验证）\n 例一：微服务下"越权和不存在"被压成同一个错误码。现象是非本人访问别人的简历时，页面只提示"简历不存在"。定位过程是逐层往上打接口，发现 resume-service 本身能正确返回 403，而匹配服务读简历时**把下游的业务码丢掉了**，三种情况都被压成 null，上层统一抛出"简历不存在"。修法是把"读简历 + 判定"提到控制器层，保留下游原始业务码并翻译成 401/403/404；同时**刻意让"非本人"和"本人查不存在的简历"返回同一个 403**，不泄露某条记录是否存在。验证是用四类身份 × 五种情形做了一张真响应矩阵。\n 例二：网关开着自动路由时，任何人可以 /<服务名>/** 直达后端服务，绕过业务鉴权读到简历手机号。修法是把 discovery.locator.enabled 关掉，只保留显式业务路由。',
 '这题一定要有"定位过程"和"验证方式"，而不是只说结论 —— 面试官考的是排查方法论。',
 '难点,排查,越权,网关'),
(47,'PROJECT','MEDIUM','为什么选 MySQL + Redis？Redis 在项目里用在哪些地方？',
 'MySQL 负责需要事务和持久化的核心数据：用户、简历、岗位、投递流水线、匹配记录；选它是因为这些数据有明确的关系与一致性要求（例如投递状态机、外键约束）。\n Redis 适合放"读写频繁、可容忍丢一点、不需要事务"的数据，惯常用法是：\n · 缓存岗位/热点数据，降低数据库压力；\n · 存登录 token 或会话，便于统一失效；\n · 做接口限流计数（配合过期时间）。\n 必须如实说明的一点：当前版本虽然引入了 Redis 依赖，但**业务代码里还没有真正落地使用**，只是接好了基础设施 —— 这是待补的点，而不是已完成的能力。',
 '把"引入了依赖但没真正用"如实讲出来，比含糊说"用了 Redis 做缓存"安全得多 —— 面试官一问细节就露馅。',
 'MySQL,Redis,缓存,如实')
ON DUPLICATE KEY UPDATE
  `direction`  = VALUES(`direction`),
  `difficulty` = VALUES(`difficulty`),
  `question`   = VALUES(`question`),
  `answer`     = VALUES(`answer`),
  `analysis`   = VALUES(`analysis`),
  `tags`       = VALUES(`tags`);

-- ----------------------------------------------------------------------------
-- 3. T169：47 题的 A/B/C/D 选项（幂等：按 id UPDATE，重复执行结果一致）
--    干扰项是"内行容易记反"的典型错法；正确项依据本文件上面的 answer 字段。
--    老库（已有表）请先跑 sql/t169_question_options.sql 加列，再跑本段或
--    sql/t169_seed_options.sql（两者内容一致）。
-- ----------------------------------------------------------------------------
UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"== 比的是引用地址（基本类型比数值），equals 默认也是比地址，但 String、Integer 等重写过，所以比的是内容；重写 equals 必须同时重写 hashCode"},{"key":"B","text":"== 比的是内容，equals 比的是地址；所以判断两个字符串内容是否相同，直接用 == 更快"},{"key":"C","text":"== 和 equals 都只比内容，区别只在于 equals 能处理 null，== 碰到 null 会抛空指针"},{"key":"D","text":"== 比地址、equals 比内容；equals 重写之后 hashCode 就无关紧要了，不重写也不影响 HashMap 取值"}]',
  `correct_option` = 'A'
WHERE `id` = 1;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"三者都不可变，只是内部拼接时的扩容策略不同，所以性能差别来自内存分配次数"},{"key":"B","text":"String 不可变，每次拼接都新建对象；StringBuilder 可变、线程不安全，单线程首选；StringBuffer 方法加了 synchronized，线程安全但有锁开销"},{"key":"C","text":"String 可变，StringBuilder 线程安全，StringBuffer 非线程安全但性能更好"},{"key":"D","text":"StringBuilder 和 StringBuffer 都线程安全，区别只是 StringBuffer 会做字符集转换"}]',
  `correct_option` = 'B'
WHERE `id` = 2;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"因为 Java 语法规定 String 必须是 final 类，不加 final 编译就通不过"},{"key":"B","text":"主要就是为了线程安全，常量池共享和 hashCode 缓存都不是设计动机"},{"key":"C","text":"为了值能被常量池安全共享、hashCode 能缓存、天然线程安全并防止类名和路径被篡改；实现上是 final 类加 private final 数组，且不暴露任何修改内部数组的方法"},{"key":"D","text":"不可变只是为了 JIT 能做逃逸分析和栈上分配，与常量池共享、hashCode 缓存都无关"}]',
  `correct_option` = 'C'
WHERE `id` = 3;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"final 修饰类不可继承、方法不可重写、变量只能赋值一次；finally 无论是否抛异常都会执行；finalize 已废弃，不要依赖它清理资源"},{"key":"B","text":"final 修饰的变量内容永远不能变，所以 final 的 List 连 add 都不允许"},{"key":"C","text":"finally 一定会执行，即使 try 里调用了 System.exit() 也照样执行"},{"key":"D","text":"finalize 是释放连接和文件句柄的标准做法，JDK 一直推荐在里面写 close"}]',
  `correct_option` = 'A'
WHERE `id` = 4;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"接口和抽象类都只能单继承，区别只是接口里不能写方法体"},{"key":"B","text":"抽象类表达 is-a，单继承，可以有成员变量和构造器；接口表达能力，可多实现，JDK8 起能有 default 方法；一般先定接口，需要共享状态或模板骨架时才用抽象类"},{"key":"C","text":"接口是能做什么、抽象类是什么，所以只要需要成员变量就一定该用接口"},{"key":"D","text":"JDK8 之后接口有了 default 方法，能力已经覆盖抽象类，抽象类可以不再使用"}]',
  `correct_option` = 'B'
WHERE `id` = 5;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"LinkedList 随机访问是 O(1)，因为节点里存了前后指针，可以直接跳到目标节点"},{"key":"B","text":"ArrayList 中间插入是 O(1)，数组支持按下标直接写入，不需要移动其他元素"},{"key":"C","text":"两者复杂度完全一致，LinkedList 唯一的优势是每个元素占用的内存更少"},{"key":"D","text":"ArrayList 底层是连续数组，随机访问 O(1)、中间插入要搬移元素 O(n)；LinkedList 是双向链表，改指针 O(1) 但定位到位置仍是 O(n)；绝大多数场景选 ArrayList"}]',
  `correct_option` = 'D'
WHERE `id` = 6;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"JDK8 是数组加链表，红黑树只在 Hashtable 里才有，HashMap 一直没用过"},{"key":"B","text":"链表长度超过 8 就立刻转成红黑树，跟数组容量没有关系"},{"key":"C","text":"默认容量 16、负载因子 0.75，元素超过 12 个就翻倍扩容；链表长度到 8 且数组长度到 64 才树化，扩容时按高低位拆成两条链表"},{"key":"D","text":"JDK8 扩容时会把每个元素重新计算 hash 再放进新数组，做法和 JDK7 完全一样"}]',
  `correct_option` = 'C'
WHERE `id` = 7;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"HashMap 并发 put 只是变慢，不会丢数据，所以小流量下可以当线程安全的用"},{"key":"B","text":"ConcurrentHashMap 在 JDK8 仍用 Segment 分段锁，默认 16 段，所以并发度上限是 16"},{"key":"C","text":"JDK8 的 ConcurrentHashMap 用 CAS 加 synchronized 锁单个桶的头结点，锁粒度更细；它不允许 null key/value，因为并发下无法区分没有这个 key 和 value 是 null"},{"key":"D","text":"ConcurrentHashMap 允许 null 值而 HashMap 不允许，这是两者最容易记反的地方"}]',
  `correct_option` = 'C'
WHERE `id` = 8;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Error 也应该 catch 住做降级处理，否则 OOM 会让服务直接挂掉"},{"key":"B","text":"NullPointerException 是 checked 异常，编译期必须 catch 或者 throws"},{"key":"C","text":"顶层是 Throwable，分 Error 和 Exception；RuntimeException 及其子类是非受检异常，编译期不强制处理，代表程序 bug；其余 Exception 是受检异常，代表可恢复的外部故障"},{"key":"D","text":"checked 异常不需要在方法签名上声明，运行时抛出来就行"}]',
  `correct_option` = 'C'
WHERE `id` = 9;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Object.clone() 默认就是深拷贝，会把引用类型字段指向的对象也复制一份"},{"key":"B","text":"浅拷贝之后两个对象完全独立，改其中一个的 List 字段不会影响另一个"},{"key":"C","text":"深拷贝只要把每个字段都赋值一遍就行，List 字段直接赋引用即可，反正是新对象"},{"key":"D","text":"浅拷贝只复制对象本身，引用类型字段仍指向同一个对象；深拷贝连引用对象一起复制，可以逐层 clone、序列化再反序列化，或手写拷贝构造"}]',
  `correct_option` = 'D'
WHERE `id` = 10;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"volatile 保证可见性和有序性，但不保证原子性；i++ 是读改写三步，多线程下仍会丢更新，要原子性得用 synchronized 或 AtomicInteger"},{"key":"B","text":"volatile 保证原子性，所以用 volatile 修饰 int 之后 i++ 就是线程安全的"},{"key":"C","text":"volatile 的可见性是通过给变量加锁实现的，本质上和 synchronized 一样"},{"key":"D","text":"volatile 修饰的变量同一时刻只能被一个线程读，所以多线程读会排队"}]',
  `correct_option` = 'A'
WHERE `id` = 11;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"先创建到 maximumPoolSize 个线程，队列满了才开始复用空闲线程"},{"key":"B","text":"Executors.newFixedThreadPool 用的是有界队列，所以线上可以放心直接用"},{"key":"C","text":"七个核心参数里没有队列容量，队列类型是由线程工厂决定的"},{"key":"D","text":"线程数不到 corePoolSize 就新建核心线程，否则进队列；队列满了才扩到 maximumPoolSize，再满才触发拒绝策略，四种策略里只有 CallerRunsPolicy 有反压效果"}]',
  `correct_option` = 'D'
WHERE `id` = 12;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"堆是线程私有的，每个线程都有自己的堆，所以不需要考虑并发问题"},{"key":"B","text":"程序计数器是线程共享的，记录的是整个 JVM 执行到了哪一行"},{"key":"C","text":"JDK8 之后方法区仍然在堆里，由永久代实现，只是改了个名字"},{"key":"D","text":"程序计数器、虚拟机栈、本地方法栈是线程私有的；堆和方法区线程共享，JDK8 起方法区由元空间实现，用的是本地内存"}]',
  `correct_option` = 'D'
WHERE `id` = 13;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"子加载器先自己尝试加载，加载不到才委派给父加载器"},{"key":"B","text":"自定义类加载器可以加载自己的 java.lang.String 覆盖核心类库，这是热部署的基础"},{"key":"C","text":"类加载器收到请求先委派给父加载器，父加载器在自己的搜索范围里找不到才由子加载器加载；这样既保护核心类库不被伪造，也避免同一个类被重复加载；SPI 是典型的打破场景"},{"key":"D","text":"双亲委派的目的是让同一个类可以被多个加载器重复加载，各自互不影响"}]',
  `correct_option` = 'C'
WHERE `id` = 14;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"IoC 是让容器负责创建和装配对象的思想，DI 是它的实现方式；实践上优先构造器注入，依赖不可变、非空、便于测试"},{"key":"B","text":"IoC 和 DI 是两件互不相关的事，IoC 指工厂模式，DI 指 setter 赋值"},{"key":"C","text":"字段注入是 Spring 官方推荐的方式，因为代码最短、看起来最清爽"},{"key":"D","text":"DI 只能用 XML 配置，用注解的方式本质上不算依赖注入"}]',
  `correct_option` = 'A'
WHERE `id` = 15;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"@PostConstruct 在属性注入之前执行，所以里面拿不到注入进来的依赖"},{"key":"B","text":"AOP 代理在实例化阶段就生成了，后面几步都是给代理对象填属性"},{"key":"C","text":"InitializingBean.afterPropertiesSet 在 init-method 之后执行，两处都写时后者会被覆盖"},{"key":"D","text":"实例化、属性填充、Aware 回调、BeanPostProcessor 前后置、初始化（@PostConstruct、afterPropertiesSet、init-method）、使用与销毁；AOP 代理在后置阶段生成"}]',
  `correct_option` = 'D'
WHERE `id` = 16;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"三级缓存存的就是提前生成好的 AOP 代理对象，二级缓存里放的是原始对象"},{"key":"B","text":"三级缓存是成品、二级是半成品、一级是 ObjectFactory，顺序从上到下"},{"key":"C","text":"构造器注入的循环依赖也能被三级缓存解决，只要把构造器改成 public"},{"key":"D","text":"一级存成品、二级存提前暴露的半成品、三级存 ObjectFactory；它只能解决单例 Bean 的字段或 setter 循环依赖，构造器注入解决不了，Spring Boot 2.6+ 还默认禁止循环依赖"}]',
  `correct_option` = 'D'
WHERE `id` = 17;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"@Resource 按类型注入，@Autowired 按名字注入，所以 @Autowired 不需要 @Qualifier"},{"key":"B","text":"@Resource 性能更好，因为它不经过 Spring 的依赖解析流程，直接反射赋值"},{"key":"C","text":"@Autowired 是 Spring 的注解，默认按类型，有多个候选时才用 @Qualifier 按名字；@Resource 是 JSR-250 规范，默认按名字，找不到再退化成按类型；@Autowired 有 required 属性"},{"key":"D","text":"@Autowired 只能写在字段上，写在构造器上会启动失败"}]',
  `correct_option` = 'C'
WHERE `id` = 18;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"JDK 动态代理可以代理没有实现接口的类，只要类不是 final 的"},{"key":"B","text":"CGLIB 能代理 final 类和 final 方法，因为它是在字节码层面改写的"},{"key":"C","text":"Spring Boot 2.x 默认用 JDK 动态代理，所以不实现接口的类无法被事务增强"},{"key":"D","text":"AOP 基于动态代理：JDK 代理要求目标类实现接口，CGLIB 生成子类；final 类、final 方法和 private 方法 CGLIB 代理不了；Spring Boot 2.x 起默认用 CGLIB"}]',
  `correct_option` = 'D'
WHERE `id` = 19;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"同类内部方法自调用也会经过代理，所以事务照常生效，不需要额外处理"},{"key":"B","text":"方法不是 public、同类内部自调用、类没被 Spring 管理、异常被自己 catch 掉、抛的是 checked 异常，都会让 @Transactional 失效"},{"key":"C","text":"只要加了 @Transactional，private 方法也能被增强，代理会拦截所有方法"},{"key":"D","text":"抛 checked 异常默认也会回滚，只有 Error 才不回滚"}]',
  `correct_option` = 'B'
WHERE `id` = 20;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"REQUIRED 是默认值，每次都会新建一个事务，和外层事务没有关系"},{"key":"B","text":"NESTED 和 REQUIRES_NEW 完全等价，都是新开一个独立事务，内外互不影响"},{"key":"C","text":"MANDATORY 表示当前没有事务就新建一个，NEVER 表示必须处在事务中"},{"key":"D","text":"共七种，默认 REQUIRED 有就加入没有就新建；REQUIRES_NEW 会挂起外层事务另开一个；NESTED 基于 savepoint，外层回滚会连内层一起回滚"}]',
  `correct_option` = 'D'
WHERE `id` = 21;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"单例 Bean 由 Spring 保证线程安全，所以 Service 里放成员变量也没问题"},{"key":"B","text":"prototype 和 singleton 一样，容器里只保留一个实例，只是创建时机不同"},{"key":"C","text":"单例 Bean 不等于线程安全，Spring 只保证只有一个实例；Bean 只要是无状态的（没有可变成员变量）就是线程安全的，在单例里存请求参数就会串号"},{"key":"D","text":"只要给方法加上 synchronized 就线程安全了，Bean 的字段有没有状态无关紧要"}]',
  `correct_option` = 'C'
WHERE `id` = 22;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"@SpringBootApplication 里的 @EnableAutoConfiguration 通过 @Import 导入选择器，读取各 jar 的自动配置清单，再用条件注解逐个过滤，只有满足条件的才注册"},{"key":"B","text":"自动配置类会被无条件全部注册，用户自己定义的 Bean 会被自动配置覆盖"},{"key":"C","text":"自动配置靠 @ComponentScan 扫描各 jar 里的 spring.factories 实现的，和 @EnableAutoConfiguration 无关"},{"key":"D","text":"@ConditionalOnMissingBean 的意思是类路径上存在这个类才生效"}]',
  `correct_option` = 'A'
WHERE `id` = 23;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"它等于 @Configuration 加 @EnableAutoConfiguration 加 @MapperScan，所以启动类不用再加扫描注解"},{"key":"B","text":"它由 @SpringBootConfiguration、@EnableAutoConfiguration、@ComponentScan 三合一；@ComponentScan 默认只扫启动类所在包及子包，所以启动类要放最外层"},{"key":"C","text":"它默认会扫描整个 classpath 上所有带 @Component 的类，不受包路径限制"},{"key":"D","text":"它由 @ComponentScan、@EnableTransactionManagement 和 @Configuration 三部分组成"}]',
  `correct_option` = 'B'
WHERE `id` = 24;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Nacos 只做配置中心，服务注册发现仍然要靠 Eureka，两者配合使用"},{"key":"B","text":"配置改完必须重启服务才生效，动态刷新还需要额外引入 Spring Cloud Bus"},{"key":"C","text":"注册中心负责注册、发现和心跳探活，配置中心负责集中管理与动态刷新；另外注册广播的 IP 必须和监听地址成对改，只改一个会让网关和 Feign 全部 503"},{"key":"D","text":"只要改了 server.address，Nacos 广播的 IP 就会自动跟着变，不需要单独配置"}]',
  `correct_option` = 'C'
WHERE `id` = 25;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Feign 靠反射直接调用远程 JVM 的方法，是二进制 RPC，不走 HTTP"},{"key":"B","text":"Feign 用 CGLIB 给接口生成子类，所以接口必须写成抽象类才能被代理"},{"key":"C","text":"Feign 在启动时为 @FeignClient 接口生成 JDK 动态代理，调用时按注解契约拼出 HTTP 请求，再用负载均衡把服务名解析成实例地址发出去"},{"key":"D","text":"服务名解析是 Ribbon 在 Feign 内部硬编码完成的，和 Spring Cloud LoadBalancer 无关"}]',
  `correct_option` = 'C'
WHERE `id` = 26;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Gateway 基于 Servlet 栈，可以和业务服务里的 Spring MVC 共用同一套 Filter"},{"key":"B","text":"网关只做请求转发，跨域必须由每个后端服务各自配置"},{"key":"C","text":"关掉 discovery.locator 只是少了一条路由，安全性和暴露面没有变化"},{"key":"D","text":"Gateway 是统一入口：按路径路由、统一跨域、可做鉴权前置，关掉 discovery.locator 后服务名直达的通道消失；它是 WebFlux 响应式的，不能和 MVC 混用"}]',
  `correct_option` = 'D'
WHERE `id` = 27;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"用 B+ 树是因为非叶子节点也存数据，一次能读到更多行，比 B 树省 IO"},{"key":"B","text":"InnoDB 用 B+ 树：非叶子只存键、数据都在叶子且叶子用双向链表串起来，所以树矮、范围查询快；B 树非叶子也存数据，同样页数能放的键更少；哈希只支持等值查询"},{"key":"C","text":"哈希索引支持范围查询，只是不支持排序，所以做范围筛选时才不用它"},{"key":"D","text":"B+ 树一般十几层，所以范围查询比 B 树慢，靠磁盘预读弥补"}]',
  `correct_option` = 'B'
WHERE `id` = 28;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"InnoDB 的二级索引叶子节点存的是行的物理地址，和 MyISAM 一样"},{"key":"B","text":"一张表可以有多个聚簇索引，主键索引只是其中默认的那一个"},{"key":"C","text":"聚簇索引叶子存整行、一张表只有一个；二级索引叶子存主键值，拿到主键再回聚簇索引查完整行就是回表；把查询列都放进索引做成覆盖索引就能避免回表"},{"key":"D","text":"只要走了索引就不会回表，回表只发生在没走索引的全表扫描里"}]',
  `correct_option` = 'C'
WHERE `id` = 29;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"联合索引 (a,b,c) 只用 b 查询也能走索引，优化器会自动补上最左列"},{"key":"B","text":"LIKE ''%张'' 能走索引，反而是 LIKE ''张%'' 走不了，因为后者要扫描全表"},{"key":"C","text":"只要 WHERE 里出现了索引列，就一定会走索引，和写法无关"},{"key":"D","text":"联合索引 (a,b,c) 相当于 (a)、(a,b)、(a,b,c) 三个索引，条件要从最左列开始且连续；对列做函数运算、隐式类型转换、LIKE 以 % 开头、OR 有一侧没索引都会失效"}]',
  `correct_option` = 'D'
WHERE `id` = 30;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"持久性靠 undo log，原子性靠 redo log，隔离性靠乐观锁"},{"key":"B","text":"一致性是手段，原子性才是事务的最终目的，其它三个都是为原子性服务"},{"key":"C","text":"隔离性靠 redo log 保证，因为未提交的数据不会写进 redo"},{"key":"D","text":"原子性靠 undo log 回滚，持久性靠 redo log 先写日志再写数据页，隔离性靠锁和 MVCC；一致性是结果，由 A、I、D 共同保证"}]',
  `correct_option` = 'D'
WHERE `id` = 31;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"MySQL 默认是读已提交，和 Oracle、PostgreSQL 保持一致"},{"key":"B","text":"读未提交能解决脏读，读已提交能解决不可重复读，可重复读能解决幻读"},{"key":"C","text":"四种从低到高是读未提交、读已提交、可重复读、串行化；MySQL 默认可重复读，并用间隙锁 Next-Key Lock 抑制了大部分幻读"},{"key":"D","text":"串行化是把事务排成队列执行，性能最差但不会加读锁"}]',
  `correct_option` = 'C'
WHERE `id` = 32;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"MVCC 靠给读操作加共享锁实现，所谓读不加锁其实是误传"},{"key":"B","text":"RC 和 RR 的区别在于 RR 额外加了表级锁，所以同一事务内两次读结果一致"},{"key":"C","text":"每行有 DB_TRX_ID 和 DB_ROLL_PTR 两个隐藏列，旧版本串成版本链；快照读时生成 ReadView 判断可见性；RC 每次快照读都重新生成，RR 只在第一次生成并复用"},{"key":"D","text":"ReadView 里记录的事务 id 只要比自己的大就一定可见，因为它已经提交了"}]',
  `correct_option` = 'C'
WHERE `id` = 33;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"脏读是读到了别人未提交的数据；不可重复读是同一行两次读值变了；幻读是同样的范围查询多出了新插入的行；前两个靠隔离级别和 MVCC，幻读在 RR 下靠间隙锁抑制"},{"key":"B","text":"不可重复读指的是读到了别人还没提交的数据，脏读指的是两次读结果不一致"},{"key":"C","text":"幻读针对的是同一行的 UPDATE，不可重复读针对的是范围查询里新增的 INSERT"},{"key":"D","text":"只要隔离级别设成可重复读，幻读就完全不会出现，不需要间隙锁"}]',
  `correct_option` = 'A'
WHERE `id` = 34;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"MyISAM 支持表级锁，所以并发写入比 InnoDB 的行级锁更好，写多的场景应该选它"},{"key":"B","text":"InnoDB 的 count(*) 有专门计数器，所以比 MyISAM 快很多"},{"key":"C","text":"MyISAM 支持事务但不支持外键，InnoDB 反过来支持外键但不支持事务"},{"key":"D","text":"InnoDB 支持事务、行级锁、外键，有 redo log 可崩溃恢复，索引是聚簇索引；MyISAM 只支持表级锁、无事务、崩溃后容易表损坏，所以 5.5 起默认用 InnoDB"}]',
  `correct_option` = 'D'
WHERE `id` = 35;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"悲观锁是先 SELECT ... FOR UPDATE 锁住再操作，乐观锁是用 version 或时间戳在提交时校验，更新影响行数为 1 才算成功"},{"key":"B","text":"乐观锁是提交前先用 SELECT ... FOR UPDATE 把行锁住，所以它比悲观锁更安全"},{"key":"C","text":"乐观锁适合写多读少、冲突频繁的场景，悲观锁适合读多写少"},{"key":"D","text":"乐观锁更新失败后应该无限重试直到成功，这样才能保证最终一致"}]',
  `correct_option` = 'A'
WHERE `id` = 36;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"先给表里所有字段都加上索引，再用 EXPLAIN 看一遍，基本上就能解决"},{"key":"B","text":"慢查询日志和 show processlist 看现象，EXPLAIN 看执行计划（重点 type、key、rows、Extra），再改索引或改写 SQL：避免对列做函数运算、做覆盖索引、深分页改游标分页，改完再 EXPLAIN 对比"},{"key":"C","text":"把 LIMIT 100000,20 改成 LIMIT 20 就能解决深分页，因为少返回了数据"},{"key":"D","text":"EXPLAIN 里只要 key 不为空就说明没问题，不用看 type 和 Extra"}]',
  `correct_option` = 'B'
WHERE `id` = 37;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"能，可重复读下 Next-Key Lock 覆盖了所有读操作，所以幻读被完全消除"},{"key":"B","text":"不能完全避免：普通快照读靠 MVCC 读历史版本，新插入的行本来就读不到；当前读才加 Next-Key Lock；先快照读再被别的事务插入、然后本事务当前读时，仍可能出现看起来像幻读的现象"},{"key":"C","text":"不能，因为可重复读级别下根本不加任何锁，全靠 MVCC 读"},{"key":"D","text":"能，只要隔离级别是可重复读并且关闭自动提交，幻读就不会出现"}]',
  `correct_option` = 'B'
WHERE `id` = 38;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"整体是采集端、后端微服务、前端三块；按领域切成用户、简历、岗位、匹配等，匹配模块改动频繁可以单独部署；代价是多了服务注册、跨服务调用和分布式鉴权，单体在这个规模其实也够用"},{"key":"B","text":"用微服务是因为单体架构无法支持 Vue 前端，必须拆开才能做到前后端分离"},{"key":"C","text":"微服务只是把代码拆到多个仓库，不会引入额外复杂度，也不会有新的故障点"},{"key":"D","text":"拆成多个服务后，服务之间可以直接互相信任，不需要考虑 token 透传和归属校验"}]',
  `correct_option` = 'A'
WHERE `id` = 39;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"网关负责业务逻辑，所以匹配算法应该写在网关里，这样所有请求都能复用"},{"key":"B","text":"开启 discovery.locator 更安全，因为多了一条直达后端服务的通道，便于排查问题"},{"key":"C","text":"统一入口与路由、统一跨域、可做鉴权前置、关掉自动路由以收敛暴露面，并且只监听回环地址；注册 IP 与监听地址必须成对改，只改一个会让转发 503"},{"key":"D","text":"注册到 Nacos 的 IP 和服务的监听地址可以只改一个，另一个会自动同步"}]',
  `correct_option` = 'C'
WHERE `id` = 40;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"采集端是独立的 Python 服务，按关键词和城市定时多轮抓取，字段校验和归一化后按业务唯一键 upsert；采集端只写库、Java 侧只读，互不影响"},{"key":"B","text":"采集端抓完直接调用 Java 的匹配接口算分，所以两边是强耦合的一体化部署"},{"key":"C","text":"重复数据靠事后人工清理，写入时不做唯一键约束，避免影响抓取速度"},{"key":"D","text":"采集端为了方便远程维护，对公网开放了数据库写权限，用固定账号直连"}]',
  `correct_option` = 'A'
WHERE `id` = 41;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"五个维度权重平均各 20 分，这样最公平，也不会因为某一维偏差过大"},{"key":"B","text":"技能匹配就是字符串完全相等，所以会 Spring Boot 但简历上写 Java 的会被判为不匹配"},{"key":"C","text":"匹配分是技能 40、城市 20、薪资 20、经验 10、学历 10；技能维借助 skill_relation 表按包含或相近关系给分，每个维度都输出得分和差距说明，保证可解释"},{"key":"D","text":"只输出一个总分就够了，展示各维度差距会让用户质疑分数，反而不利于体验"}]',
  `correct_option` = 'C'
WHERE `id` = 42;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"Feign 比 RestTemplate 快，因为它用的是自定义二进制协议，不是 HTTP"},{"key":"B","text":"Feign 声明接口就能像调本地方法一样调远程服务，服务名解析和编解码自动完成，还能统一加拦截器；项目里 token 就是靠 Feign 拦截器透传的，改鉴权要同步评估所有读简历的端点"},{"key":"C","text":"Feign 调用不需要传 token，resume-service 会自己从数据库里查出当前登录人"},{"key":"D","text":"用 RestTemplate 就完全不能做服务发现，只能写死 IP 和端口"}]',
  `correct_option` = 'B'
WHERE `id` = 43;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"身份以 token 为准，绝不接受请求体里传来的 userId；token 由 Feign 拦截器在服务间自动透传；前端要同时看 HTTP 状态码和响应体 code，因为存在两种鉴权失败口径"},{"key":"B","text":"接口根据请求体里的 userId 判断身份最方便，token 只用来判断用户有没有登录"},{"key":"C","text":"网关对 /api/admin/** 返回的是 HTTP 200 加业务码 403，不会返回真的 HTTP 401"},{"key":"D","text":"服务之间走内网可信，所以 Feign 调用不需要带 token，resume-service 也不用校验归属"}]',
  `correct_option` = 'A'
WHERE `id` = 44;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"已经接入通用大模型，PDF 直接丢给模型就能输出结构化 JSON，各字段准确率很高"},{"key":"B","text":"结构化解析是按格式抽取姓名、城市、薪资、技能、经历等落成多张表；文本增强那块之前是 mock 占位，尚未真正接入模型；AI 不可用时接口不报错，返回 aiAvailable=false 并用规则内核填结论"},{"key":"C","text":"AI 不可用时详情接口直接返回 500，让前端提示用户稍后重试，这样最诚实"},{"key":"D","text":"AI 不可用时返回空数据，页面什么都不显示，避免用户看到不完整的信息"}]',
  `correct_option` = 'B'
WHERE `id` = 45;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"难点主要是界面配色和响应式布局，为了几处间距调整改了很多 CSS"},{"key":"B","text":"越权和不存在必须返回不同的错误码，否则用户不知道自己错在哪，安全可以往后放"},{"key":"C","text":"遇到问题直接升级 Spring 版本就解决了，没有做定位，因为框架升级通常能覆盖这类 bug"},{"key":"D","text":"现象是非本人访问别人的简历只提示简历不存在；定位发现 match-service 把下游业务码丢了，三种情况被压成 null；修法是把读简历和判定提到控制器层保留原始码，并刻意让非本人和不存在返回同一个 403 不泄露存在性"}]',
  `correct_option` = 'D'
WHERE `id` = 46;

UPDATE `interview_question` SET
  `options_json`   = '[{"key":"A","text":"MySQL 放需要事务和持久化的核心数据；Redis 适合缓存、token、限流计数；但要如实说，当前版本只是引入了 Redis 依赖，业务代码还没真正落地使用"},{"key":"B","text":"所有数据都放 Redis，MySQL 只做冷备，这样读取速度最快"},{"key":"C","text":"Redis 已经用在岗位缓存和 token 存储上，压测显示接口 QPS 提升了三倍"},{"key":"D","text":"选 Redis 是因为它支持事务和复杂关联查询，能替代 MySQL 做主要存储"}]',
  `correct_option` = 'A'
WHERE `id` = 47;


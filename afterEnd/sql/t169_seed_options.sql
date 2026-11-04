-- ============================================================================
-- T169 —— 47 题 A/B/C/D 选项种子（可单独执行，不依赖重导整份 e2 种子）
-- ----------------------------------------------------------------------------
-- 前置：已执行 t169_question_options.sql（加了 options_json / correct_option 两列）
-- 执行：mysql -uroot -p123456 smart_resume < t169_seed_options.sql
--
-- 幂等：全部是 UPDATE ... WHERE id = n，重复执行结果一致；不动 answer / analysis。
-- 干扰项原则：三条错项都是"内行容易记反/记半截"的典型错法，不是凑数。
-- 正确项严格依据 e2_interview_question.sql 里现有的 answer 字段，不与其矛盾。
-- ============================================================================

SET NAMES utf8mb4;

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

-- ----------------------------------------------------------------------------
-- 自检（跑完这里应当：非空 47、异常 0 行）
-- ----------------------------------------------------------------------------
-- ① 有选项的题数（期望 47）
SELECT COUNT(*) AS with_options
  FROM `interview_question` WHERE `options_json` IS NOT NULL;

-- ② options_json 非法 JSON / 长度不是 4 / correct_option 不在 ABCD（期望 0 行）
SELECT `id`, `correct_option`, JSON_VALID(`options_json`) AS json_ok
  FROM `interview_question`
 WHERE `options_json` IS NOT NULL
   AND (JSON_VALID(`options_json`) = 0
        OR JSON_LENGTH(`options_json`) <> 4
        OR `correct_option` NOT IN ('A','B','C','D'));

-- ③ key 不是 A/B/C/D 各一次（期望 0 行）
SELECT t.`id`, GROUP_CONCAT(x.`k` ORDER BY x.`k`) AS keys_in_json
  FROM `interview_question` t
  JOIN JSON_TABLE(t.`options_json`, '$[*]' COLUMNS (`k` CHAR(1) PATH '$.key')) x
 WHERE t.`options_json` IS NOT NULL
 GROUP BY t.`id`
HAVING keys_in_json <> 'A,B,C,D';

-- ④ 选项文字长度不在 10~120 字（期望 0 行）
SELECT t.`id`, x.`k`, CHAR_LENGTH(x.`txt`) AS chars
  FROM `interview_question` t
  JOIN JSON_TABLE(t.`options_json`, '$[*]'
       COLUMNS (`k` CHAR(1) PATH '$.key', `txt` TEXT PATH '$.text')) x
 WHERE t.`options_json` IS NOT NULL
   AND (CHAR_LENGTH(x.`txt`) < 10 OR CHAR_LENGTH(x.`txt`) > 120);

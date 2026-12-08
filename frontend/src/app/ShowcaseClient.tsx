"use client";
import { honorPeriodLabel } from './honor/academicYears';
import TrainingTeachers, { type TrainingTeacher } from '@/app/components/TrainingTeachers';
import RatedName from '@/app/components/RatedName';
import React, { useEffect, useState, useRef } from 'react';
import { Card, Row, Col, Typography, Button, Empty, Avatar, Tag, ConfigProvider } from 'antd';
import { useRouter } from 'next/navigation';
import { 
    TrophyOutlined,
    LeftOutlined, RightOutlined, PauseOutlined, CaretRightOutlined,
    ArrowRightOutlined, 
    DownOutlined, ArrowDownOutlined, SettingOutlined,
    UserOutlined, 
    DoubleRightOutlined,
    GlobalOutlined,
    NotificationOutlined,
    BookOutlined,
    CalendarOutlined,
    ClockCircleOutlined,
    FileTextOutlined,
    FireOutlined,
} from '@ant-design/icons';
import axios from 'axios';
import dayjs from 'dayjs';
import SiteHeader from './components/SiteHeader';
import Link from 'next/link';
import { getEventStatus, getTrainingStatus, loadShowcase, SHOWCASE_REVALIDATE_SECONDS } from './showcaseData';
import type { ShowcaseData } from './showcaseData';

const { Title } = Typography;

const defaultBgs = ['/paa-background.svg'];

export interface CarouselItem {
    imageUrl: string;
    linkUrl: string;
    title?: string;
    theme?: 'light' | 'dark';
}

export interface HonorItem {
    uid?: string;
    termName?: string;
    imageUrl: string;
    title?: string;
    academicYear?: string;
    sortOrder?: number;
}

export interface NoticeItem {
    infoId: number;
    title: string;
    createTime: string;
    type: string;
}

export interface EventItem {
    eventId: number;
    name: string;
    signupStart: string;
    signupEnd: string;
    eventStart: string;
    eventEnd: string;
    status?: number;
}

export interface TrainingItem {
    trainId: number;
    name: string;
    signupStart: string;
    signupEnd: string;
    trainStart: string;
    trainEnd: string;
    termName?: string;
    teachers?: TrainingTeacher[];
    teacherName?: string;
    publisherName?: string;
    signupCount?: number;
    maxCount?: number;
}

export interface UnifiedContest {
    id: number;
    name: string;
    startTime: string;
    url: string;
    platform: string;
}

export interface CadreMember {
    memberId: number;
    userId?: number;
    realName: string;
    department: string;
    position: string;
    sortOrder?: number;
    avatarUrl?: string;
    introduction?: string;
}

interface ShowcaseProps {
    initial: ShowcaseData;
    renderedAt: number;
}

const defaultDeptOrder = ['理事团', '办公室', '宣传部', '组织部', '技术部', '监察部'];

const sortCadres = (members: CadreMember[]) => {
    return [...members].sort((a, b) => {
        const indexA = defaultDeptOrder.indexOf(a.department);
        const indexB = defaultDeptOrder.indexOf(b.department);

        if (indexA !== -1 && indexB !== -1 && indexA !== indexB) return indexA - indexB;
        if (indexA !== -1 && indexB === -1) return -1;
        if (indexA === -1 && indexB !== -1) return 1;
        if (a.department !== b.department) return String(a.department).localeCompare(String(b.department));
        return (a.sortOrder || 0) - (b.sortOrder || 0);
    });
};

const sortDepartments = (departments: string[]) => {
    return [...departments].sort((a, b) => {
        const indexA = defaultDeptOrder.indexOf(a);
        const indexB = defaultDeptOrder.indexOf(b);
        if (indexA !== -1 && indexB !== -1) return indexA - indexB;
        if (indexA !== -1) return -1;
        if (indexB !== -1) return 1;
        return a.localeCompare(b);
    });
};

const ShowcaseHome: React.FC<ShowcaseProps> = ({ initial, renderedAt }) => {
    const router = useRouter();
    const navigate = router.push;
    const contentRef = useRef<HTMLDivElement>(null);
    const swipeStart = useRef<{ x: number; y: number } | null>(null);
    const heroRef = useRef<HTMLElement>(null);
    const honorsRef = useRef<HTMLElement>(null);
    
    const [recovery, setRecovery] = useState<{ renderedAt: number; data: ShowcaseData } | null>(null);
    const [slideshowPaused, setSlideshowPaused] = useState(false);
    const [currentBgIndex, setCurrentBgIndex] = useState(0);
    const [mobileNews, setMobileNews] = useState('notice');
    const [department, setSelectedDept] = useState<string | null>(null);
    const fallback = recovery?.renderedAt === renderedAt ? recovery.data : null;
    const carouselList = fallback?.backgrounds ?? initial.backgrounds ?? [];
    const honorsList = fallback?.honors ?? initial.honors ?? [];
    const noticeList = fallback?.notices ?? initial.notices ?? [];
    const newsList = fallback?.news ?? initial.news ?? [];
    const publicityList = fallback?.publicity ?? initial.publicity ?? [];
    const trainingList = fallback?.trainings ?? initial.trainings ?? [];
    const localEvents = fallback?.events ?? initial.events ?? [];
    const trackerContests = fallback?.tracker ?? initial.tracker ?? [];
    const cadreList = React.useMemo(() => sortCadres(fallback?.cadres ?? initial.cadres ?? []), [fallback?.cadres, initial.cadres]);
    const departments = React.useMemo(() => sortDepartments([...new Set(cadreList.map(member => member.department))]), [cadreList]);
    const selectedDept = department && departments.includes(department) ? department : (departments[0] ?? '');
    const backgroundImageCount = carouselList.length > 0 ? carouselList.length : defaultBgs.length;
    const backgroundSlideCount = backgroundImageCount + 1;
    const hasConfiguredPhotos = carouselList.length > 0;
    const visiblePhoto = currentBgIndex > 0 ? carouselList[currentBgIndex - 1] : undefined;
    const photoLink = visiblePhoto?.linkUrl?.trim();
    const validPhotoLink = photoLink && /^(?:https?:\/\/|\/(?!\/))/i.test(photoLink) ? photoLink : null;

    useEffect(() => {
        const mobile = window.matchMedia('(max-width:767px)');
        const selectCover = () => setCurrentBgIndex(mobile.matches && hasConfiguredPhotos ? 1 : 0);
        selectCover();
        mobile.addEventListener('change', selectCover);
        return () => mobile.removeEventListener('change', selectCover);
    }, [hasConfiguredPhotos]);

    const swipeSlide = (event: React.TouchEvent<HTMLElement>) => {
        const start = swipeStart.current;
        swipeStart.current = null;
        const touch = event.changedTouches[0];
        if (!start || !touch || event.touches.length) return;
        const dx = touch.clientX - start.x;
        const dy = touch.clientY - start.y;
        if (Math.abs(dx) < 38 || Math.abs(dx) < Math.abs(dy) * 1.5) return;
        setCurrentBgIndex(index => (index + (dx < 0 ? 1 : -1) + backgroundSlideCount) % backgroundSlideCount);
    };

    useEffect(() => {
        // A fresh server result is already displayed. Retry only unavailable sections,
        // or refresh the full snapshot on a late navigation to a previously loaded route.
        const stale = Date.now() - renderedAt >= SHOWCASE_REVALIDATE_SECONDS * 1000;
        if (!stale && Object.values(initial).every(section => section !== null)) return;
        const request = new AbortController();
        void loadShowcase(async path => {
            const response = await axios.get(`/api${path}`, { signal: request.signal });
            return response.data;
        }, section => stale || initial[section] === null).then(data => {
            if (!request.signal.aborted) setRecovery({ renderedAt, data });
        });
        return () => request.abort();
    }, [initial, renderedAt]);

    // Index 0 is the welcome slide over the global dynamic background.
    useEffect(() => {
        if (backgroundSlideCount <= 1) return;
        const motion = window.matchMedia('(prefers-reduced-motion: reduce)');
        const mobile = window.matchMedia('(max-width:767px)');
        let timer: number | undefined;

        const updateSlideshow = () => {
            window.clearInterval(timer);
            if (motion.matches) {
                setCurrentBgIndex(mobile.matches && hasConfiguredPhotos ? 1 : 0);
                return;
            }

            if (mobile.matches && slideshowPaused) return;
            timer = window.setInterval(() => {
                if ((!mobile.matches || !document.hidden) && !heroRef.current?.contains(document.activeElement)) {
                    setCurrentBgIndex((index) => (index + 1) % backgroundSlideCount);
                }
            }, 6000);
        };

        updateSlideshow();
        motion.addEventListener('change', updateSlideshow);
        mobile.addEventListener('change', updateSlideshow);
        return () => {
            window.clearInterval(timer);
            motion.removeEventListener('change', updateSlideshow);
            mobile.removeEventListener('change', updateSlideshow);
        };
    }, [backgroundSlideCount, slideshowPaused, hasConfiguredPhotos]);

    useEffect(() => {
        const content = contentRef.current;
        if (!content || !('IntersectionObserver' in window)) return;

        const reveal = (item: Element) => {
            item.removeAttribute('data-showcase-reveal-pending');
            observer.unobserve(item);
        };
        const observer = new IntersectionObserver((entries) => {
            entries.forEach(({ isIntersecting, target }) => {
                if (isIntersecting) reveal(target);
            });
        }, { rootMargin: '0px 0px -36px' });

        const offscreenItems = Array.from(content.querySelectorAll('.reveal-item')).filter((item) =>
            item.getBoundingClientRect().top >= window.innerHeight && !item.contains(document.activeElement)
        );
        offscreenItems.forEach((item) => {
            item.setAttribute('data-showcase-reveal-pending', '');
            observer.observe(item);
        });

        const revealOnFocus = (event: FocusEvent) => {
            if (!(event.target instanceof Element)) return;
            const item = event.target.closest('[data-showcase-reveal-pending]');
            if (item) reveal(item);
        };
        content.addEventListener('focusin', revealOnFocus);
        return () => {
            observer.disconnect();
            content.removeEventListener('focusin', revealOnFocus);
            offscreenItems.forEach((item) => item.removeAttribute('data-showcase-reveal-pending'));
        };
    }, []);

    const scrollBehavior = (): ScrollBehavior =>
        window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth';

    const scrollToHonors = () => {
        const honors = honorsRef.current;
        honors?.focus({ preventScroll: true });
        honors?.scrollIntoView({
            behavior: scrollBehavior(),
            block: 'start'
        });
    };

    const formatCadrePosition = (member: CadreMember) => {
        return `${member.department} · ${member.position}`;
    };

    const overlayBg = currentBgIndex === 0
        ? 'rgba(255, 255, 255, 0)'
        : 'rgba(255, 255, 255, 0.08)';

    // Font color and outline styles (Welcome page is ALWAYS clean light theme style now)
    // Font color and outline styles (Welcome page is ALWAYS clean light theme style now)
    const mainTitleColor = '#1f1f1f';
    const mainTitleOutline = 'none';
    const gradientTextStroke = 'none';

    const subtitleColor = '#595959';
    const subtitleOutline = 'none';

    const tagBg = 'rgba(24, 144, 255, 0.08)';
    const tagBorder = '1px solid rgba(24, 144, 255, 0.15)';
    const tagTextColor = '#1890ff';

    const infoBtnStyle = { 
        height: 48, 
        padding: '0 28px', 
        fontSize: 16, 
        border: '1px solid #d9d9d9', 
        background: 'rgba(255, 255, 255, 0.8)', 
        color: '#262626', 
        backdropFilter: 'blur(8px)' 
    };

    const scrollTextShadow = 'none';
    const scrollTextColor = '#8c8c8c';
    const gearsShadow = 'none';

    const noticeGroups = [
        { title: '通知', icon: <NotificationOutlined />, color: '#1890ff', list: noticeList, type: 'notice' },
        { title: '新闻', icon: <FireOutlined />, color: '#ff4d4f', list: newsList, type: 'news' },
        { title: '公示', icon: <FileTextOutlined />, color: '#52c41a', list: publicityList, type: 'publicity' }
    ];

    const getNoticeRoute = (type: string, id: number) => {
        if (type === 'news') return `/news/${id}`;
        if (type === 'publicity') return `/publicity/${id}`;
        return `/notice/${id}`;
    };

    const getNoticeListRoute = (type: string) => {
        if (type === 'news') return '/news';
        if (type === 'publicity') return '/publicity';
        return '/notice';
    };

    const renderEmpty = (text: string) => (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={text} style={{ padding: '20px 0' }} />
    );

    const renderNoticeCard = (item: NoticeItem, color: string, type: string) => (
        <Link
            key={item.infoId}
            href={getNoticeRoute(type, item.infoId)}
            style={{
                display: 'block',
                color: 'inherit',
                textDecoration: 'none',
                padding: '14px 0',
                borderBottom: '1px solid rgba(0,0,0,0.06)',
                cursor: 'pointer'
            }}
        >
            <div style={{ display: 'flex', gap: 12, alignItems: 'flex-start' }}>
                <div style={{
                    width: 46,
                    height: 46,
                    borderRadius: 8,
                    background: `${color}14`,
                    color,
                    display: 'flex',
                    flexDirection: 'column',
                    alignItems: 'center',
                    justifyContent: 'center',
                    flexShrink: 0
                }}>
                    <span style={{ fontSize: 16, fontWeight: 800, lineHeight: 1 }}>{dayjs(item.createTime).format('DD')}</span>
                    <span style={{ fontSize: 10, marginTop: 3 }}>{dayjs(item.createTime).format('MM月')}</span>
                </div>
                <div style={{ minWidth: 0, flex: 1 }}>
                    <h3 style={{
                        fontSize: 15,
                        fontWeight: 700,
                        color: '#262626',
                        margin: '0 0 6px',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap'
                    }}>
                        {item.title}
                    </h3>
                    <span style={{ color: '#8c8c8c', fontSize: 12 }}>
                        <CalendarOutlined /> {dayjs(item.createTime).format('YYYY-MM-DD')}
                    </span>
                </div>
            </div>
        </Link>
    );

    const renderTrainingCard = (item: TrainingItem) => {
        const status = getTrainingStatus(item);
        return (
            <Link key={item.trainId} href={`/training/${item.trainId}`} style={{ display: 'block', color: 'inherit', textDecoration: 'none', padding: '12px 0', borderBottom: '1px solid rgba(0,0,0,0.06)', cursor: 'pointer' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, marginBottom: 8, minWidth: 0 }}>
                    <h3 style={{ fontSize: 15, fontWeight: 700, color: '#262626', margin: 0, minWidth: 0, flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{item.name}</h3>
                    <Tag color={status.color} style={{ flexShrink: 0, margin: 0 }}>{status.text}</Tag>
                </div>
                <div style={{ color: '#8c8c8c', fontSize: 12, lineHeight: 1.8 }}>
                    <div><UserOutlined /> 讲师：<TrainingTeachers teachers={item.teachers} fallback={item.teacherName || '待定'} /></div>
                    <div><ClockCircleOutlined /> 开课：{dayjs(item.trainStart).format('MM-DD HH:mm')}</div>
                </div>
            </Link>
        );
    };

    const renderLocalEventCard = (item: EventItem) => {
        const status = getEventStatus(item);
        return (
            <Link key={item.eventId} href={`/contest/signup/${item.eventId}`} style={{ display: 'block', color: 'inherit', textDecoration: 'none', padding: '12px 0', borderBottom: '1px solid rgba(0,0,0,0.06)', cursor: 'pointer' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, marginBottom: 8, minWidth: 0 }}>
                    <h3 style={{ fontSize: 15, fontWeight: 700, color: '#262626', margin: 0, minWidth: 0, flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{item.name}</h3>
                    <Tag color={status.color} style={{ flexShrink: 0, margin: 0 }}>{status.text}</Tag>
                </div>
                <div style={{ color: '#8c8c8c', fontSize: 12 }}>
                    <ClockCircleOutlined /> 比赛：{dayjs(item.eventStart).format('MM-DD HH:mm')}
                </div>
            </Link>
        );
    };

    const getOjColor = (platform: string) => {
        const p = (platform || '').toLowerCase();
        if (p.includes('codeforces')) return '#f50';
        if (p.includes('nowcoder')) return '#faad14';
        if (p.includes('atcoder')) return '#2f54eb';
        if (p.includes('luogu')) return '#fa8c16';
        return '#13c2c2';
    };

    const renderTrackerCard = (item: UnifiedContest) => (
        <div key={`${item.platform}-${item.url}-${item.id}`} style={{ padding: '12px 0', borderBottom: '1px solid rgba(0,0,0,0.06)', minWidth: 0 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', gap: 10, marginBottom: 8 }}>
                <Tag color={getOjColor(item.platform)} style={{ margin: 0 }}>{item.platform}</Tag>
                <span style={{ color: '#8c8c8c', fontSize: 12 }}>{dayjs(item.startTime).format('MM-DD HH:mm')}</span>
            </div>
            <a href={item.url} target="_blank" rel="noreferrer" style={{ color: '#262626', fontSize: 15, fontWeight: 700, display: 'block', minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {item.name}
            </a>
        </div>
    );

    return (
        <div className="showcase-root" style={{ position: 'relative', width: '100%', minHeight: '100vh', overflow: 'visible' }}>
            {/* 艺术字体与样式样式引入 */}
            <style>{`
                
                .showcase-font-title {
                    font-family: 'Space Grotesk', 'Outfit', -apple-system, sans-serif;
                    letter-spacing: -0.5px;
                }
                .showcase-font-body {
                    font-family: 'Outfit', -apple-system, sans-serif;
                }
                
                .showcase-header a {
                    transition: color 0.3s ease, opacity 0.3s ease;
                }
                .showcase-header a:hover {
                    color: #1890ff !important;
                    opacity: 1 !important;
                }
                
                .showcase-scroll-container {
                    position: relative;
                    z-index: 10;
                }

                .showcase-section {
                    position: relative;
                    box-sizing: border-box;
                }

                .showcase-hero-section {
                    display: flex;
                    align-items: center;
                    justify-content: center;
                    min-height: 100vh;
                    min-height: 100dvh;
                    padding: 78px 20px 92px;
                    overflow: hidden;
                    text-align: center;
                }

                .showcase-content-section {
                    padding: clamp(28px, 3.5vw, 44px) 20px 20px;
                    scroll-margin-top: 72px;
                }

                .showcase-members-section {
                    padding-bottom: clamp(36px, 5vw, 60px);
                }

                .showcase-scroll-cue {
                    padding: 0;
                    border: 0;
                    background: transparent;
                }

                .showcase-notice-grid,
                .showcase-schedule-grid {
                    display: grid;
                    grid-template-columns: repeat(3, minmax(0, 1fr));
                    gap: 20px;
                    align-items: stretch;
                }
                .showcase-schedule-column {
                    min-width: 0;
                    height: 100%;
                }
                .showcase-schedule-card-title {
                    min-width: 0;
                    flex: 1;
                }
                
                @media (max-width: 768px), (max-height: 520px) {
                    .showcase-hero-section {
                        padding: 72px 16px 88px;
                    }
                    .showcase-hero-content {
                        width: 100% !important;
                        padding: 8px 0 !important;
                    }
                    .showcase-hero-tag {
                        padding: 1px 8px !important;
                        margin-bottom: 7px !important;
                        font-size: 11px !important;
                        line-height: 18px !important;
                    }
                    .showcase-hero-title {
                        margin-bottom: 5px !important;
                        font-size: clamp(24px, 7vw, 34px) !important;
                        line-height: 1.1 !important;
                    }
                    .showcase-hero-subtitle {
                        margin-bottom: 12px !important;
                        font-size: clamp(12px, 3.5vw, 15px) !important;
                        line-height: 1.3 !important;
                        letter-spacing: 1.5px !important;
                    }
                    .showcase-hero-action .ant-btn {
                        height: 32px !important;
                        padding-inline: 14px !important;
                        font-size: 12px !important;
                    }
                }

                @media (max-width: 768px) {
                    .aurora-container .noise-overlay,
                    .aurora-container .aurora-blob {
                        display: none;
                    }
                    .showcase-content-section {
                        padding: 28px 16px 16px;
                        scroll-margin-top: 60px;
                    }
                    .showcase-members-section {
                        padding-bottom: 36px;
                    }
                    .showcase-content-section h2.ant-typography {
                        font-size: 22px !important;
                        line-height: 1.25 !important;
                    }
                    .showcase-section-heading-row {
                        align-items: flex-start !important;
                        gap: 12px;
                    }
                    .showcase-section-heading-row > div {
                        min-width: 0;
                    }
                    .showcase-section-heading-row .ant-btn {
                        padding-inline: 4px;
                    }
                    .showcase-section .ant-card-body {
                        padding: 18px 16px !important;
                    }
                    .showcase-notice-grid,
                    .showcase-schedule-grid {
                        grid-template-columns: 1fr;
                        gap: 16px;
                    }
                    .showcase-nav-links {
                        display: none !important;
                    }
                    .showcase-header {
                        padding: 0 16px !important;
                    }
                }

                @media (min-width: 769px) and (prefers-reduced-motion: no-preference) {
                    .showcase-content-section .reveal-item {
                        transition: opacity 760ms ease-out, transform 760ms cubic-bezier(0.22, 1, 0.36, 1);
                    }

                    .showcase-content-section [data-showcase-reveal-pending]:not(:focus-within) {
                        opacity: 0;
                        transform: translateY(36px);
                        transition: none;
                    }

                    .showcase-content-section .reveal-item:focus-within {
                        transition: none;
                    }
                }

                @media (prefers-reduced-motion: reduce) {
                    .showcase-root .bg-slider-image,
                    .showcase-root .showcase-hero-content,
                    .showcase-root .showcase-scroll-cue {
                        transition: none !important;
                    }
                    .showcase-root .bg-slider-image.active {
                        transform: none;
                    }
                    .showcase-root .spin-cw,
                    .showcase-root .spin-ccw {
                        animation: none;
                    }
                }
                
                /* Glowing soft aurora blobs */
                .aurora-blob {
                    position: absolute;
                    width: 550px;
                    height: 550px;
                    border-radius: 50%;
                    filter: blur(140px);
                    opacity: 0.13;
                    mix-blend-mode: multiply;
                    pointer-events: none;
                    z-index: 2;
                }
                .aurora-blue {
                    background: #1890ff;
                    top: -10%;
                    left: -5%;
                    animation: float-blob-1 22s infinite alternate ease-in-out;
                }
                .aurora-purple {
                    background: #722ed1;
                    bottom: -15%;
                    right: -5%;
                    animation: float-blob-2 26s infinite alternate ease-in-out;
                }
                .aurora-cyan {
                    background: #13c2c2;
                    top: 35%;
                    right: 25%;
                    animation: float-blob-3 18s infinite alternate ease-in-out;
                }
                
                @keyframes float-blob-1 {
                    0% { transform: translate(0, 0) scale(1); }
                    50% { transform: translate(120px, 80px) scale(1.15); }
                    100% { transform: translate(40px, 160px) scale(0.9); }
                }
                @keyframes float-blob-2 {
                    0% { transform: translate(0, 0) scale(1.1); }
                    50% { transform: translate(-140px, -100px) scale(0.85); }
                    100% { transform: translate(-80px, 40px) scale(1.2); }
                }
                @keyframes float-blob-3 {
                    0% { transform: translate(0, 0) scale(0.9); }
                    50% { transform: translate(80px, -60px) scale(1.1); }
                    100% { transform: translate(-40px, -120px) scale(1); }
                }
                
                /* Background image crossfade slider */
                .bg-slider-image {
                    position: absolute;
                    top: 0;
                    left: 0;
                    width: 100%;
                    height: 100%;
                    background-size: cover;
                    background-position: center;
                    background-repeat: no-repeat;
                    transition: opacity 1.8s ease-in-out, transform 8s ease-out;
                    opacity: 0;
                    z-index: 1;
                }
                .bg-slider-image.active {
                    opacity: 1.0;
                    transform: scale(1.05);
                }

                /* Gear rotating animations */
                @keyframes rotate-cw {
                    0% { transform: rotate(0deg); }
                    100% { transform: rotate(360deg); }
                }
                @keyframes rotate-ccw {
                    0% { transform: rotate(0deg); }
                    100% { transform: rotate(-360deg); }
                }
                .spin-cw {
                    animation: rotate-cw 12s linear infinite;
                }
                .spin-ccw {
                    animation: rotate-ccw 9s linear infinite;
                }
                
            `}</style>

            <div className="site-public-app public-home-header"><SiteHeader onBrandClick={() => window.scrollTo({ top: 0, behavior: scrollBehavior() })} /></div>

            <div ref={contentRef} className="showcase-scroll-container">
                <section ref={heroRef} data-showcase-section="0" className="showcase-section showcase-hero-section"
                    aria-label="首页轮播" onTouchStart={event => {
                        const touch = event.touches[0];
                        swipeStart.current = event.touches.length === 1 && window.matchMedia('(max-width:767px)').matches
                            && !(event.target as Element).closest('button,a') ? { x: touch.clientX, y: touch.clientY } : null;
                    }} onTouchEnd={swipeSlide} onTouchCancel={() => { swipeStart.current = null; }}>
                    <div className="aurora-container" aria-hidden="true" style={{
                        position: 'absolute',
                        inset: 0,
                        overflow: 'hidden',
                        background: 'transparent',
                        pointerEvents: 'none',
                        zIndex: 1
                    }}>
                        <div className="noise-overlay" style={{ opacity: 0, transition: 'opacity 1s ease-in-out' }} />

                        <div style={{
                            width: '100%',
                            height: '100%',
                            position: 'relative',
                            zIndex: 2
                        }}>
                            {/* Welcome Slide Background (Slide 0) */}
                            <div
                                className={`bg-slider-image ${currentBgIndex === 0 ? 'active' : ''}`}
                                style={{
                                    background: 'transparent',
                                    zIndex: 1
                                }}
                            >
                                {/* Grid overlay */}
                                <div style={{
                                    position: 'absolute',
                                    top: 0,
                                    left: 0,
                                    width: '100%',
                                    height: '100%',
                                    backgroundImage: 'linear-gradient(rgba(0,0,0,0.02) 1px, transparent 1px), linear-gradient(90deg, rgba(0,0,0,0.02) 1px, transparent 1px)',
                                    backgroundSize: '50px 50px',
                                    backgroundPosition: 'center center',
                                    opacity: 0.6
                                }} />
                            </div>

                            {/* Image Slides */}
                            {carouselList.length > 0 ? (
                                carouselList.map((item, idx) => (
                                    <div
                                        key={idx}
                                        className={`bg-slider-image ${idx === currentBgIndex - 1 ? 'active' : ''}`}
                                        style={{ backgroundImage: `url(${item.imageUrl})` }}
                                    />
                                ))
                            ) : (
                                defaultBgs.map((url, idx) => (
                                    <div
                                        key={idx}
                                        className={`bg-slider-image ${idx === currentBgIndex - 1 ? 'active' : ''}`}
                                        style={{ backgroundImage: `url(${url})` }}
                                    />
                                ))
                            )}

                            {/* Glassmorphism translucent backdrop overlay to maintain high-end look and readability */}
                            <div style={{
                                position: 'absolute',
                                top: 0,
                                left: 0,
                                width: '100%',
                                height: '100%',
                                    background: overlayBg,
                                zIndex: 2,
                                transition: 'background 0.5s ease-in-out'
                            }} />

                            {/* Colorful Aurora Blobs floating around */}
                            <div className="aurora-blob aurora-blue" style={{ opacity: 0, transition: 'opacity 1.5s ease-in-out' }} />
                            <div className="aurora-blob aurora-purple" style={{ opacity: 0, transition: 'opacity 1.5s ease-in-out' }} />
                            <div className="aurora-blob aurora-cyan" style={{ opacity: 0, transition: 'opacity 1.5s ease-in-out' }} />
                        </div>
                    </div>

                    <ConfigProvider theme={{ inherit: false }}>
                    <div inert={currentBgIndex !== 0} style={{
                            background: 'transparent',
                            padding: '16px 40px',
                            maxWidth: 880,
                            width: 'calc(100% - 48px)',
                            margin: '0 auto',
                            display: 'flex',
                            flexDirection: 'column',
                            alignItems: 'center',
                            zIndex: 5,
                            opacity: currentBgIndex === 0 ? 1 : 0,
                            transform: currentBgIndex === 0 ? 'translateY(0)' : 'translateY(-20px)',
                            transition: 'opacity 0.8s cubic-bezier(0.16, 1, 0.3, 1), transform 0.8s cubic-bezier(0.16, 1, 0.3, 1)',
                        }} className="showcase-hero-content">
                        <Tag 
                            className="showcase-hero-tag"
                            style={{ 
                                fontSize: 13, 
                                padding: '4px 16px', 
                                borderRadius: 20, 
                                marginBottom: 20, 
                                border: tagBorder, 
                                background: tagBg, 
                                color: tagTextColor, 
                                fontWeight: 600,
                                transition: 'all 0.5s ease'
                            }}
                        >
                            领航校内算法竞技 · 赋能算法学习成长
                        </Tag>
                        
                        <h1 
                            className="showcase-font-title showcase-hero-title"
                            style={{ 
                                fontSize: 'calc(24px + 2.5vw)', 
                                fontWeight: 800, 
                                color: mainTitleColor, 
                                lineHeight: 1.2, 
                                margin: '0 0 16px 0', 
                                textShadow: mainTitleOutline,
                                transition: 'all 0.5s ease'
                            }}
                        >
                            Welcome to Program <br/>
                            <span 
                                style={{ 
                                    background: 'linear-gradient(90deg, #1890ff 0%, #13c2c2 100%)', 
                                    WebkitBackgroundClip: 'text', 
                                    WebkitTextFillColor: 'transparent',
                                    WebkitTextStroke: gradientTextStroke,
                                    transition: 'all 0.5s ease'
                                }}
                            >
                                Algorithm Association
                            </span>
                        </h1>
                        
                        <p 
                            className="showcase-font-title showcase-hero-subtitle"
                            style={{ 
                                fontSize: 'calc(14px + 0.6vw)', 
                                color: subtitleColor, 
                                fontWeight: 600, 
                                letterSpacing: 3, 
                                marginBottom: 36, 
                                textShadow: subtitleOutline,
                                transition: 'all 0.5s ease'
                            }}
                        >
                            欢迎来到PAA 竞赛管理平台
                        </p>
                        
                        <div className="showcase-hero-action" style={{ display: 'flex', gap: 16, flexWrap: 'wrap', justifyContent: 'center' }}>
                            <Link href="/intro">
                                <Button 
                                    size="large" 
                                    shape="round" 
                                    style={infoBtnStyle}
                                >
                                    了解协会简介
                                </Button>
                            </Link>
                        </div>
                    </div>

                    {/* Rotating SVG gears indicator at bottom */}
                    <button type="button" className="showcase-scroll-cue" disabled={currentBgIndex !== 0} onClick={scrollToHonors} style={{
                            position: 'absolute',
                            bottom: 24,
                            left: '50%',
                            display: 'flex',
                            flexDirection: 'column',
                            alignItems: 'center',
                            cursor: 'pointer',
                            zIndex: 30,
                            opacity: currentBgIndex === 0 ? 1 : 0,
                            transform: currentBgIndex === 0 ? 'translateX(-50%) translateY(0)' : 'translateX(-50%) translateY(20px)',
                            transition: 'opacity 0.8s cubic-bezier(0.16, 1, 0.3, 1), transform 0.8s cubic-bezier(0.16, 1, 0.3, 1)',
                            pointerEvents: currentBgIndex === 0 ? 'auto' : 'none'
                        }}>
                        <span aria-hidden="true"
                            style={{ 
                                display: 'flex', 
                                alignItems: 'center', 
                                height: 40, 
                                width: 80, 
                                justifyContent: 'center', 
                                position: 'relative',
                                filter: gearsShadow,
                                transition: 'filter 0.5s ease'
                            }}
                        >
                            <SettingOutlined className="spin-cw" style={{ fontSize: 32, color: '#1890ff', position: 'absolute', left: 16 }} />
                            <SettingOutlined className="spin-ccw" style={{ fontSize: 20, color: '#13c2c2', position: 'absolute', left: 42, top: 4 }} />
                        </span>
                        <span 
                            className="showcase-font-body" 
                            style={{ 
                                fontSize: 12, 
                                color: scrollTextColor, 
                                letterSpacing: 2, 
                                marginTop: 4, 
                                display: 'flex', 
                                alignItems: 'center', 
                                gap: 4,
                                textShadow: scrollTextShadow,
                                transition: 'all 0.5s ease'
                            }}
                        >
                            下滑探索 <ArrowDownOutlined style={{ fontSize: 10 }} />
                        </span>
                    </button>
                    </ConfigProvider>
                    <div className="association-hero" inert={currentBgIndex !== 0} data-visible={currentBgIndex === 0}>
                        <div className="association-hero-copy">
                            <p className="association-school">PAA</p>
                            <h1>程序设计<span>算法协会</span></h1>
                            <p className="association-english" lang="en">Programming and Algorithm Association</p>
                            <div className="association-hero-actions">
                                <Link href="/contest/signup">比赛报名 <ArrowRightOutlined aria-hidden="true" /></Link>
                                <Link href="/intro">协会简介</Link>
                            </div>
                        </div>
                        <div className="association-seal" aria-hidden="true">
                            <div><img src="/paa-mark.svg" alt="" width={186} height={186} /></div>
                        </div>
                    </div>
                    {visiblePhoto && (visiblePhoto.title || validPhotoLink) && <div className="association-photo-caption">
                        {validPhotoLink ? <a href={validPhotoLink}>{visiblePhoto.title || '查看详情'} <ArrowRightOutlined aria-hidden="true" /></a> : visiblePhoto.title}
                    </div>}
                    <div className="association-hero-controls">
                        <button type="button" className="association-honors-link" onClick={scrollToHonors}>协会荣誉 <DownOutlined aria-hidden="true" /></button>
                        <div className="association-slide-nav" aria-label="首页轮播">
                            <button type="button" aria-label="上一张" onClick={() => setCurrentBgIndex(i => (i + backgroundSlideCount - 1) % backgroundSlideCount)}><LeftOutlined aria-hidden="true" /></button>
                            <span>{currentBgIndex + 1} / {backgroundSlideCount}</span>
                            <button type="button" aria-label="下一张" onClick={() => setCurrentBgIndex(i => (i + 1) % backgroundSlideCount)}><RightOutlined aria-hidden="true" /></button>
                            <button type="button" aria-label={slideshowPaused ? '播放轮播' : '暂停轮播'} aria-pressed={slideshowPaused} onClick={() => setSlideshowPaused(p => !p)}>
                                {slideshowPaused ? <CaretRightOutlined aria-hidden="true" /> : <PauseOutlined aria-hidden="true" />}
                            </button>
                        </div>
                    </div>
                </section>

                {/* Section 2: Association Honors */}
                <div className="site-public-app public-home-content">
                <div className="public-home-hub">
                    <nav className="public-home-shortcuts" aria-label="常用服务">
                        <Link href="/contest/signup"><CalendarOutlined aria-hidden="true" />比赛报名</Link>
                        <Link href="/certificate"><FileTextOutlined aria-hidden="true" />我的证书</Link>
                        <Link href="/tracker"><GlobalOutlined aria-hidden="true" />刷题统计</Link>
                        <Link href="/rank"><TrophyOutlined aria-hidden="true" />积分排名</Link>
                    </nav>
                    <section className="public-home-feed">
                        <div className="public-feed-heading"><h2>协会动态</h2><Link href={getNoticeListRoute(mobileNews)}>更多 <ArrowRightOutlined aria-hidden="true" /></Link></div>
                        <div className="public-segment" role="group" aria-label="资讯类别">
                            {noticeGroups.map(group => <button type="button" key={group.type} aria-pressed={mobileNews === group.type} onClick={() => setMobileNews(group.type)}>{group.title}</button>)}
                        </div>
                        {noticeGroups.filter(group => group.type === mobileNews).map(group => <div key={group.type}>
                            {group.list.slice(0, 3).map(item => <Link className="public-feed-story" key={item.infoId} href={getNoticeRoute(group.type, item.infoId)}><span>{item.title}</span><time dateTime={item.createTime}>{dayjs(item.createTime).format('MM-DD')}</time></Link>)}
                            {group.list.length === 0 && <p>暂无{group.title}</p>}
                        </div>)}
                    </section>
                </div>
                <section ref={honorsRef} data-showcase-section="1" className="showcase-section showcase-content-section" tabIndex={-1} aria-labelledby="showcase-honors-title">
                    <div style={{ maxWidth: 1200, margin: '0 auto', width: '100%' }}>
                        <div style={{ textAlign: 'center', marginBottom: 32 }} className="reveal-item">
                            <Title id="showcase-honors-title" level={2} className="showcase-font-title" style={{ fontSize: '32px', fontWeight: 800, letterSpacing: 2 }}>荣誉墙</Title>
                            <div style={{ width: 48, height: 4, background: '#1890ff', margin: '12px auto 0', borderRadius: 2 }} />
                        </div>

                        <div className="reveal-item">
                            {honorsList.length === 0 ? (
                                renderEmpty('暂无荣誉记录')
                            ) : (
                                <Row className="public-card-gallery honor-gallery" gutter={[{ xs: 10, sm: 16, md: 24 }, { xs: 10, sm: 16, md: 24 }]} justify="center">
                                    {honorsList.map((item, idx) => (
                                        <Col xs={12} md={8} key={item.uid || idx}>
                                            <Card
                                                hoverable
                                                cover={item.imageUrl ? (
                                                    <div style={{ height: 200, overflow: 'hidden', position: 'relative' }}>
                                                        <img
                                                            loading="lazy"
                                                            alt={item.title || '协会荣誉'}
                                                            src={item.imageUrl}
                                                            style={{ width: '100%', height: '100%', objectFit: 'cover', transition: 'transform 0.5s' }}
                                                            className="honor-img"
                                                        />
                                                    </div>
                                                ) : undefined}
                                                style={{ borderRadius: 12, overflow: 'hidden', border: 'none', background: 'rgba(255,255,255,0.7)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 20px rgba(0,0,0,0.03)' }}
                                                bodyStyle={{ padding: 20 }}
                                            >
                                                <Card.Meta
                                                    title={<span style={{ fontSize: 16, fontWeight: 700, color: '#262626', whiteSpace: 'normal', display: '-webkit-box', WebkitLineClamp: 2, WebkitBoxOrient: 'vertical', minHeight: 48 }}>{item.title}</span>}
                                                    description={<span style={{ fontSize: 13, color: '#8c8c8c' }}>{honorPeriodLabel(item) || '协会官方荣誉壁报记录'}</span>}
                                                />
                                            </Card>
                                        </Col>
                                    ))}
                                </Row>
                            )}

                            <div style={{ textAlign: 'center', marginTop: 32 }}>
                                <Link href="/honor">
                                    <Button
                                        type="dashed"
                                        shape="round"
                                        icon={<DoubleRightOutlined />}
                                        style={{ padding: '0 24px', height: 40, background: 'rgba(255,255,255,0.5)', borderColor: '#d9d9d9' }}
                                    >
                                        查看全部荣誉
                                    </Button>
                                </Link>
                            </div>
                        </div>
                    </div>
                </section>

                {/* Section 3: Association News */}
                <section data-showcase-section="2" className="showcase-section showcase-content-section">
                    <div style={{ maxWidth: 1200, margin: '0 auto', width: '100%' }}>
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-end', marginBottom: 30, borderBottom: '1px solid rgba(0,0,0,0.06)', paddingBottom: 14 }} className="reveal-item showcase-section-heading-row">
                            <div>
                                <Title level={2} className="showcase-font-title" style={{ fontSize: '32px', fontWeight: 800, margin: 0 }}>协会要闻</Title>
                                <p style={{ color: '#8c8c8c', margin: '8px 0 0 0', fontSize: 14 }}>实时获取通知、新闻、公示三类主要内容</p>
                            </div>
                            <Link href="/notice">
                                <Button type="link" icon={<ArrowRightOutlined />} style={{ color: '#1890ff', fontSize: 15, fontWeight: 600 }}>
                                    全部要闻
                                </Button>
                            </Link>
                        </div>

                        <div className="showcase-notice-grid reveal-item">
                            {noticeGroups.map((group) => (
                                <Card
                                    key={group.type}
                                    style={{ minWidth: 0, borderRadius: 12, border: 'none', background: 'rgba(255,255,255,0.72)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 20px rgba(0,0,0,0.025)' }}
                                    styles={{ body: { padding: '22px 22px 16px' } }}
                                >
                                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                                        <div style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 18, fontWeight: 800, color: '#262626' }}>
                                            <span style={{ color: group.color }}>{group.icon}</span>
                                            {group.title}
                                        </div>
                                        <Link href={getNoticeListRoute(group.type)}>
                                            <Button type="link" size="small" style={{ paddingInline: 0, color: group.color }}>
                                                更多
                                            </Button>
                                        </Link>
                                    </div>
                                    {group.list.length > 0
                                        ? group.list.slice(0, 5).map((item) => renderNoticeCard(item, group.color, group.type))
                                        : renderEmpty(`暂无${group.title}`)}
                                </Card>
                            ))}
                        </div>
                    </div>
                </section>

                {/* Section 4: Trainings and Contests */}
                <section data-showcase-section="3" className="showcase-section showcase-content-section">
                    <div style={{ maxWidth: 1200, margin: '0 auto', width: '100%' }}>
                        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-end', marginBottom: 30, borderBottom: '1px solid rgba(0,0,0,0.06)', paddingBottom: 14 }} className="reveal-item showcase-section-heading-row">
                            <div>
                                <Title level={2} className="showcase-font-title" style={{ fontSize: '32px', fontWeight: 800, margin: 0 }}>近期安排</Title>
                                <p style={{ color: '#8c8c8c', margin: '8px 0 0 0', fontSize: 14 }}>近期培训、近期线下赛、近期线上赛一屏速览</p>
                            </div>
                            <Link href="/training">
                                <Button type="link" icon={<ArrowRightOutlined />} style={{ color: '#1890ff', fontSize: 15, fontWeight: 600 }}>
                                    查看培训
                                </Button>
                            </Link>
                        </div>

                        <div className="showcase-schedule-grid reveal-item">
                            <div className="showcase-schedule-column">
                                <Card style={{ height: '100%', borderRadius: 12, border: 'none', background: 'rgba(255,255,255,0.72)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 20px rgba(0,0,0,0.025)' }} bodyStyle={{ padding: '22px 22px 16px' }}>
                                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                                        <div className="showcase-schedule-card-title" style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 18, fontWeight: 800, color: '#262626' }}>
                                            <BookOutlined style={{ color: '#722ed1' }} /> 近期培训
                                        </div>
                                        <Link href="/training"><Button type="link" size="small" style={{ paddingInline: 0 }}>全部</Button></Link>
                                    </div>
                                    {trainingList.length > 0 ? trainingList.slice(0, 4).map(renderTrainingCard) : renderEmpty('暂无培训')}
                                </Card>
                            </div>
                            <div className="showcase-schedule-column">
                                <Card style={{ height: '100%', borderRadius: 12, border: 'none', background: 'rgba(255,255,255,0.72)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 20px rgba(0,0,0,0.025)' }} bodyStyle={{ padding: '22px 22px 16px' }}>
                                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                                        <div className="showcase-schedule-card-title" style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 18, fontWeight: 800, color: '#262626' }}>
                                            <TrophyOutlined style={{ color: '#faad14' }} /> 近期线下赛
                                        </div>
                                        <Link href="/contest/signup"><Button type="link" size="small" style={{ paddingInline: 0 }}>全部</Button></Link>
                                    </div>
                                    {localEvents.length > 0 ? localEvents.slice(0, 4).map(renderLocalEventCard) : renderEmpty('暂无线下赛')}
                                </Card>
                            </div>
                            <div className="showcase-schedule-column">
                                <Card style={{ height: '100%', borderRadius: 12, border: 'none', background: 'rgba(255,255,255,0.72)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 20px rgba(0,0,0,0.025)' }} bodyStyle={{ padding: '22px 22px 16px' }}>
                                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 6 }}>
                                        <div className="showcase-schedule-card-title" style={{ display: 'flex', alignItems: 'center', gap: 10, fontSize: 18, fontWeight: 800, color: '#262626' }}>
                                            <GlobalOutlined style={{ color: '#13c2c2' }} /> 近期线上赛
                                        </div>
                                        <Link href="/tracker"><Button type="link" size="small" style={{ paddingInline: 0 }}>全部</Button></Link>
                                    </div>
                                    {trackerContests.length > 0 ? trackerContests.slice(0, 4).map(renderTrackerCard) : renderEmpty('暂无线上赛')}
                                </Card>
                            </div>
                        </div>
                    </div>
                </section>

                {/* Section 5: Association Members */}
                <section data-showcase-section="4" className="showcase-section showcase-content-section showcase-members-section">
                    <div style={{ maxWidth: 1200, margin: '0 auto', width: '100%' }}>
                        <div style={{ textAlign: 'center', marginBottom: 32 }} className="reveal-item">
                            <Title level={2} className="showcase-font-title" style={{ fontSize: '32px', fontWeight: 800, letterSpacing: 2 }}>协会干部</Title>
                            <p style={{ color: '#8c8c8c', margin: '8px 0 0 0', fontSize: 14 }}>引领技术浪潮，服务协会会员的精英管理骨干</p>
                            <div style={{ width: 48, height: 4, background: '#13c2c2', margin: '12px auto 0', borderRadius: 2 }} />
                        </div>

                        <div className="reveal-item">
                            {cadreList.length === 0 ? (
                                <Empty description="暂无当前届别干部数据" />
                            ) : (
                                <>
                                    {/* Department Switch Tabs */}
                                    <div style={{ display: 'flex', justifyContent: 'center', gap: 10, marginBottom: 22, flexWrap: 'wrap' }}>
                                        {departments
                                            .map(dept => (
                                                <Button
                                                    key={dept}
                                                    type={selectedDept === dept ? "primary" : "default"}
                                                    shape="round"
                                                    onClick={() => setSelectedDept(dept)}
                                                    style={selectedDept === dept ? {
                                                        background: 'linear-gradient(135deg, #13c2c2 0%, #1890ff 100%)',
                                                        border: 'none',
                                                        boxShadow: '0 4px 10px rgba(24, 144, 255, 0.2)',
                                                        color: '#fff',
                                                        fontWeight: 600
                                                    } : {
                                                        background: 'rgba(255, 255, 255, 0.6)',
                                                        backdropFilter: 'blur(5px)',
                                                        border: '1px solid #d9d9d9',
                                                        color: '#595959'
                                                    }}
                                                >
                                                    {dept}
                                                </Button>
                                            ))
                                        }
                                    </div>

                                    {/* Active Department Members Grid */}
                                    <Row className="public-card-gallery member-gallery" gutter={[{ xs: 10, sm: 16, md: 20 }, { xs: 12, sm: 16, md: 20 }]} justify="center" style={{ padding: '10px 4px' }}>
                                        {cadreList
                                            .filter(member => member.department === selectedDept)
                                            .map((member) => {
                                                // 确定职位标签色彩
                                                let tagColor = 'blue';
                                                if (member.position === '理事长' || member.position === '部长') {
                                                    tagColor = 'gold';
                                                } else if (member.position === '副理事长' || member.position === '副部长') {
                                                    tagColor = 'cyan';
                                                } else if (member.position === '团支书') {
                                                    tagColor = 'purple';
                                                } else {
                                                    tagColor = 'default';
                                                }

                                                return (
                                                    <Col xs={12} sm={12} md={6} key={member.memberId}>
                                                        <Card
                                                            hoverable
                                                            bodyStyle={{ padding: '24px 20px', textAlign: 'center' }}
                                                            style={{ borderRadius: 12, border: 'none', background: 'rgba(255,255,255,0.7)', backdropFilter: 'blur(8px)', boxShadow: '0 4px 24px rgba(0,0,0,0.02)' }}
                                                        >
                                                            <Avatar
                                                                size={80}
                                                                src={member.avatarUrl || '/avatar-default.svg'}
                                                                style={{ border: '3px solid #fff', boxShadow: '0 4px 10px rgba(0,0,0,0.06)', marginBottom: 16 }}
                                                            />
                                                            <div style={{ fontSize: 18, fontWeight: 700, color: '#262626', marginBottom: 6 }}>
                                                                {member.userId ? (
                                                                    <a
                                                                        href={`/profile/${member.userId}`}
                                                                        style={{ color: '#262626', textDecoration: 'none' }}
                                                                        onClick={(e) => { e.stopPropagation(); navigate(`/profile/${member.userId}`); }}
                                                                    >
                                                                        <RatedName userId={member.userId} name={member.realName} />
                                                                    </a>
                                                                ) : (
                                                                    member.realName
                                                                )}
                                                            </div>
                                                            <div style={{ marginBottom: 12 }}>
                                                                <Tag color={tagColor} style={{ padding: '2px 10px', borderRadius: 4, fontSize: 11, fontWeight: 600 }}>
                                                                    {formatCadrePosition(member)}
                                                                </Tag>
                                                            </div>
                                                            <p style={{
                                                                color: '#8c8c8c',
                                                                fontSize: 13,
                                                                fontStyle: member.introduction ? 'italic' : 'normal',
                                                                margin: 0,
                                                                height: 38,
                                                                overflow: 'hidden',
                                                                display: '-webkit-box',
                                                                WebkitLineClamp: 2,
                                                                WebkitBoxOrient: 'vertical',
                                                                lineHeight: 1.4
                                                            }}>
                                                                {member.introduction || '“这个成员很懒，什么都没留下”'}
                                                            </p>
                                                        </Card>
                                                    </Col>
                                                );
                                            })
                                        }
                                    </Row>
                                </>
                            )}

                            <div style={{ textAlign: 'center', marginTop: 32 }}>
                                <Link href="/member">
                                    <Button
                                        type="dashed"
                                        shape="round"
                                        icon={<UserOutlined />}
                                        style={{ padding: '0 24px', height: 40, background: 'rgba(255,255,255,0.5)', borderColor: '#d9d9d9' }}
                                    >
                                        了解历届协会干部成员
                                    </Button>
                                </Link>
                            </div>
                        </div>
                    </div>
                </section>
                </div>

            </div>

            <style>{`
                .honor-img:hover {
                    transform: scale(1.08);
                }
                .noise-overlay {
                    position: absolute;
                    top: 0;
                    left: 0;
                    width: 100%;
                    height: 100%;
                    pointer-events: none;
                    z-index: 3;
                    background-image: url("data:image/svg+xml,%3Csvg viewBox='0 0 200 200' xmlns='http://www.w3.org/2000/svg'%3E%3Cfilter id='noiseFilter'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.65' numOctaves='3' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23noiseFilter)'/%3E%3C/svg%3E");
                }
            `}</style>
        </div>
    );
};

export default ShowcaseHome;

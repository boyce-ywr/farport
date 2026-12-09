trace window: 5736 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     112.9     1.39     2.33
traversal                                                72      77.1     1.07     1.36
draw-VRI[MainActivity]                                   72      76.5     1.06     1.35
Record View#draw()                                       72      73.0     1.01     1.28
AndroidOwner:draw                                        72      71.9     1.00     1.26
input                                                    81      24.0     0.30     0.70
VRI[MainActivity]                                        81      23.8     0.29     0.67
AndroidOwner:onTouch                                     95      19.8     0.21     0.76
animation                                                72      11.2     0.16     0.38
postAndWait                                              72       3.0     0.04     0.06
deliverInputEvent src=0x# eventTimeNano=# id=0xea58f      1       1.2     1.15     1.15
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.02
ViewPostImeInputStage id=0xea58f6d7                       1       0.9     0.86     0.86
deliverInputEvent src=0x# eventTimeNano=# id=0xdd#d4      1       0.9     0.85     0.85
ViewPostImeInputStage id=0xdd#d4                          1       0.8     0.75     0.75
deliverInputEvent src=0x# eventTimeNano=# id=0xcb88b      1       0.6     0.60     0.60
deliverInputEvent src=0x# eventTimeNano=# id=0xce#        1       0.6     0.59     0.59
deliverInputEvent src=0x# eventTimeNano=# id=0xf36c#      1       0.6     0.58     0.58
ViewPostImeInputStage id=0xce#                            1       0.6     0.58     0.58
ViewPostImeInputStage id=0xcb88bfe6                       1       0.6     0.57     0.57
deliverInputEvent src=0x# eventTimeNano=# id=0xfc#d8      1       0.6     0.57     0.57
ViewPostImeInputStage id=0xf36c#                          1       0.6     0.57     0.57
ViewPostImeInputStage id=0xfc#d8                          1       0.5     0.55     0.55
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.5     0.27     0.32
ViewPostImeInputStage id=0xf#                             2       0.5     0.25     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xe8e#e      1       0.4     0.39     0.39
deliverInputEvent src=0x# eventTimeNano=# id=0xc#a6d      1       0.4     0.39     0.39
deliverInputEvent src=0x# eventTimeNano=# id=0xcec2b      1       0.4     0.39     0.39
deliverInputEvent src=0x# eventTimeNano=# id=0xc#bb       1       0.4     0.39     0.39
ViewPostImeInputStage id=0xc#a6d4                         1       0.4     0.37     0.37
deliverInputEvent src=0x# eventTimeNano=# id=0xec36b      1       0.4     0.37     0.37
Choreographer#onVsync                                    81       0.4     0.00     0.04
deliverInputEvent src=0x# eventTimeNano=# id=0xf8b77      1       0.4     0.36     0.36
ViewPostImeInputStage id=0xe8e#e                          1       0.4     0.36     0.36
ViewPostImeInputStage id=0xcec2b5f0                       1       0.4     0.36     0.36
ViewPostImeInputStage id=0xc#bb                           1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xec08f      1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xe9f48      1       0.4     0.35     0.35
deliverInputEvent src=0x# eventTimeNano=# id=0xd0af#      1       0.3     0.35     0.35
ViewPostImeInputStage id=0xec36baf5                       1       0.3     0.35     0.35

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               72     375.1     5.21    15.61
Drawing  0.00  0.00 #.00 #.00                            72     369.4     5.13    15.53
eglSwapBuffersWithDamageKHR                              72     326.4     4.53     6.45
egl::Surface::swapWithDamage                             72     326.0     4.53     6.45
WindowSurfaceVk::swapImpl                                72     325.8     4.52     6.44
WindowSurfaceVk::present                                 72     325.6     4.52     6.44
QueuePresentKHR                                          72     322.5     4.48     6.39
~GraphicBuffer                                           72      15.7     0.22     0.68
freeBuffer                                               72      15.6     0.22     0.68
flush commands                                           72      15.6     0.22     0.37
reportMetricsWithPresentTime                             72      11.1     0.15    10.35
queueBuffer                                             144       8.6     0.06     0.15
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    144       7.9     0.05     0.11
ContextVk::flushAndSubmitCommands                       144       3.4     0.02     0.06
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          72       3.3     0.05     0.06
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    144       2.3     0.02     0.04
PathStencilCoverOp                                      144       2.3     0.02     0.06
Renderer::flushRenderPassCommands                       144       2.3     0.02     0.04
RenderPassCommandBufferHelper::flushToPrimary           144       2.1     0.01     0.04
AtlasTextOp                                             288       2.0     0.01     0.02
SecondaryCommandBuffer::executeCommands                 216       1.7     0.01     0.04
syncFrameState                                           72       1.7     0.02     0.04
prepareTree                                              72       1.4     0.02     0.03
FramebufferVk::clear                                    216       1.2     0.01     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 216       1.2     0.01     0.01
importBuffer                                             72       1.2     0.02     0.11
FillRectOp                                              432       1.2     0.00     0.02
Clear                                                   144       1.2     0.01     0.04
GetPhysicalDeviceSurfaceCapabilities2KHR                216       1.0     0.00     0.01
Acquire Swap Image Before Swap                           72       1.0     0.01     0.11
AcquireNextImageKHR                                      72       0.9     0.01     0.11
query                                                  1656       0.9     0.00     0.00
Renderer::flushOutsideRPCommands                         72       0.8     0.01     0.03
CommandQueue::submitCommands                            144       0.7     0.01     0.01
CircularRRectOp                                         288       0.7     0.00     0.01
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     72       0.7     0.01     0.10
DrawAtlasPathOp                                         144       0.6     0.00     0.02
egl::Surface::prepareSwap                               144       0.6     0.00     0.02
CommandQueue::queueSubmit                               144       0.5     0.00     0.01
dumpingMemoryStatistics                                  72       0.4     0.01     0.02
